package unluac.test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import unluac.Configuration;
import unluac.decompile.Code;
import unluac.decompile.analysis.BasicBlock;
import unluac.decompile.analysis.ControlFlowGraph;
import unluac.parse.BHeader;
import unluac.parse.LFunction;

import static unluac.test.SyntheticChunk.*;

/**
 * Unit tests for the bytecode analysis package (PLAN.md Phase 3), run on
 * synthetic Lua 5.1 bytecode assembled by {@link SyntheticChunk}. A plain
 * runner in the style of the other test mains: exits nonzero on failure.
 */
public class AnalysisTest {

  private static int failures = 0;

  public static void main(String[] args) {
    testStraightLine();
    testIf();
    testWhile();
    testNumericFor();
    testTFor();
    testLoadBoolSkip();
    testClosurePhantoms();
    testSetListPhantom();
    if(failures != 0) {
      System.out.println("FAILED: " + failures + " analysis test failure(s)");
      System.exit(1);
    } else {
      System.out.println("OK: analysis tests passed");
    }
  }

  static ControlFlowGraph cfg(Func main) {
    LFunction f = parse(main);
    return new ControlFlowGraph(f, new Code(f));
  }

  static LFunction parse(Func main) {
    ByteBuffer buffer = ByteBuffer.wrap(SyntheticChunk.assemble(main));
    buffer.order(ByteOrder.LITTLE_ENDIAN);
    return new BHeader(buffer, new Configuration()).main;
  }

  static void check(boolean condition, String message) {
    if(!condition) {
      failures++;
      System.out.println("FAIL: " + message);
    }
  }

  /** Asserts block index -> [begin, end] and successor block indices. */
  static void checkBlock(ControlFlowGraph cfg, String name, int index, int begin, int end, int... successors) {
    BasicBlock block = cfg.blocks.get(index);
    check(block.begin == begin && block.end == end,
        name + ": block " + index + " is [" + block.begin + ".." + block.end + "], expected [" + begin + ".." + end + "]");
    check(block.successors.size() == successors.length,
        name + ": block " + index + " has " + block.successors.size() + " successors, expected " + successors.length);
    for(int succ : successors) {
      boolean found = false;
      for(BasicBlock actual : block.successors) {
        if(actual.index == succ) found = true;
      }
      check(found, name + ": block " + index + " missing successor " + succ);
    }
  }

  private static void testStraightLine() {
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABC(RETURN, 0, 1, 0));
    ControlFlowGraph cfg = cfg(f);
    check(cfg.blocks.size() == 1, "straight: expected 1 block, got " + cfg.blocks.size());
    checkBlock(cfg, "straight", 0, 1, 3);
  }

  private static void testIf() {
    // 1 LOADK; 2 EQ; 3 JMP +1 (->5); 4 LOADK (then); 5 RETURN
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABC(EQ, 0, 0, 0));
    f.add(iAsBx(JMP, 0, 1));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABC(RETURN, 0, 1, 0));
    ControlFlowGraph cfg = cfg(f);
    check(cfg.blocks.size() == 4, "if: expected 4 blocks, got " + cfg.blocks.size());
    checkBlock(cfg, "if", 0, 1, 2, 1, 2);
    checkBlock(cfg, "if", 1, 3, 3, 3);
    checkBlock(cfg, "if", 2, 4, 4, 3);
    checkBlock(cfg, "if", 3, 5, 5);
    check(cfg.blocks.get(3).predecessors.size() == 2, "if: join block should have 2 predecessors");
  }

  private static void testWhile() {
    // 1 LOADK; 2 EQ; 3 JMP +2 (->6); 4 LOADK (body); 5 JMP -4 (->2); 6 RETURN
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABC(EQ, 0, 0, 0));
    f.add(iAsBx(JMP, 0, 2));
    f.add(iABx(LOADK, 1, 0));
    f.add(iAsBx(JMP, 0, -4));
    f.add(iABC(RETURN, 0, 1, 0));
    ControlFlowGraph cfg = cfg(f);
    check(cfg.blocks.size() == 5, "while: expected 5 blocks, got " + cfg.blocks.size());
    checkBlock(cfg, "while", 1, 2, 2, 2, 3);
    checkBlock(cfg, "while", 3, 4, 5, 1); // body loops back to the condition
    check(cfg.blockAt(2).predecessors.size() == 2, "while: condition should have entry + back edge");
  }

  private static void testNumericFor() {
    // 1..3 LOADK init/limit/step; 4 FORPREP +1 (->6); 5 body LOADK; 6 FORLOOP -2 (->5); 7 RETURN
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABx(LOADK, 2, 0));
    f.add(iAsBx(FORPREP, 0, 1));
    f.add(iABx(LOADK, 4, 0));
    f.add(iAsBx(FORLOOP, 0, -2));
    f.add(iABC(RETURN, 0, 1, 0));
    ControlFlowGraph cfg = cfg(f);
    checkBlock(cfg, "for", 0, 1, 4, 2);    // FORPREP jumps to FORLOOP
    checkBlock(cfg, "for", 1, 5, 5, 2);    // body falls into FORLOOP
    checkBlock(cfg, "for", 2, 6, 6, 3, 1); // FORLOOP: exit or loop to body
  }

  private static void testTFor() {
    // 1 JMP +1 (->3); 2 body LOADK; 3 TFORLOOP (5.1: falls into back JMP or skips it); 4 JMP -3 (->2); 5 RETURN
    Func f = new Func();
    f.add(iAsBx(JMP, 0, 1));
    f.add(iABx(LOADK, 3, 0));
    f.add(iABC(TFORLOOP, 0, 0, 1));
    f.add(iAsBx(JMP, 0, -3));
    f.add(iABC(RETURN, 0, 1, 0));
    ControlFlowGraph cfg = cfg(f);
    checkBlock(cfg, "tfor", 0, 1, 1, 2);    // prep JMP to TFORLOOP
    checkBlock(cfg, "tfor", 1, 2, 2, 2);    // body falls into TFORLOOP
    checkBlock(cfg, "tfor", 2, 3, 3, 3, 4); // TFORLOOP: back JMP or exit
    checkBlock(cfg, "tfor", 3, 4, 4, 1);    // back JMP to body
  }

  private static void testLoadBoolSkip() {
    // 1 EQ; 2 JMP +1 (->4); 3 LOADBOOL C=1 (skips ->5); 4 LOADBOOL; 5 RETURN
    Func f = new Func();
    f.add(iABC(EQ, 0, 0, 0));
    f.add(iAsBx(JMP, 0, 1));
    f.add(iABC(LOADBOOL, 0, 1, 1));
    f.add(iABC(LOADBOOL, 0, 0, 0));
    f.add(iABC(RETURN, 0, 1, 0));
    ControlFlowGraph cfg = cfg(f);
    checkBlock(cfg, "loadbool", 2, 3, 3, 4); // LOADBOOL C!=0 jumps over line 4
    checkBlock(cfg, "loadbool", 3, 4, 4, 4);
  }

  private static void testClosurePhantoms() {
    // 1 CLOSURE (child with 1 upvalue); 2 MOVE (inline upvalue binding, phantom); 3 RETURN
    Func child = new Func();
    child.numUpvalues = 1;
    child.add(iABC(RETURN, 0, 1, 0));
    Func f = new Func();
    f.children.add(child);
    f.add(iABx(CLOSURE, 0, 0));
    f.add(iABC(MOVE, 0, 1, 0));
    f.add(iABC(RETURN, 0, 1, 0));
    ControlFlowGraph cfg = cfg(f);
    check(cfg.isPhantom(2), "closure: inline upvalue binding should be phantom");
    check(cfg.blocks.size() == 1, "closure: expected 1 block, got " + cfg.blocks.size());
    checkBlock(cfg, "closure", 0, 1, 3);
  }

  private static void testSetListPhantom() {
    // 1 NEWTABLE; 2 LOADK; 3 SETLIST C=0; 4 raw count word (phantom); 5 RETURN
    Func f = new Func();
    f.add(iABC(NEWTABLE, 0, 0, 0));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABC(SETLIST, 0, 1, 0));
    f.add(1); // raw data word
    f.add(iABC(RETURN, 0, 1, 0));
    ControlFlowGraph cfg = cfg(f);
    check(cfg.isPhantom(4), "setlist: C==0 data word should be phantom");
    check(cfg.blocks.size() == 1, "setlist: expected 1 block, got " + cfg.blocks.size());
  }

}
