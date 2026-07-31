package unluac.test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

import java.util.ArrayList;
import java.util.List;

import unluac.Configuration;
import unluac.decompile.Code;
import unluac.decompile.analysis.BasicBlock;
import unluac.decompile.analysis.ControlFlowGraph;
import unluac.decompile.analysis.LifetimeAnalysis;
import unluac.decompile.analysis.LifetimeAnalysis.Chain;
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
    testChainInlineTemp();
    testChainMultiUseLocal();
    testChainStatementGap();
    testChainCrossBlock();
    testChainMultiDefJoin();
    testChainCapture();
    testChainForLoop();
    testChainTestSet();
    testChainGenericForSetup();
    testDominanceUnreachablePred();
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

  static List<Chain> chains(Func main, int register) {
    LFunction f = parse(main);
    Code code = new Code(f);
    List<Chain> all = LifetimeAnalysis.analyze(f, code, new ControlFlowGraph(f, code));
    List<Chain> result = new ArrayList<Chain>();
    for(Chain chain : all) {
      if(chain.register == register) result.add(chain);
    }
    return result;
  }

  static int count(List<Chain> chains, int kind) {
    int n = 0;
    for(Chain chain : chains) {
      if(chain.kind == kind) n++;
    }
    return n;
  }

  static Chain firstOf(List<Chain> chains, int kind) {
    for(Chain chain : chains) {
      if(chain.kind == kind) return chain;
    }
    return null;
  }

  private static void testChainInlineTemp() {
    // 1 LOADK s0; 2 LOADK s1; 3 ADD s2 s0 s1; 4 RETURN s2 2
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABC(ADD, 2, 0, 1));
    f.add(iABC(RETURN, 2, 2, 0));
    for(int register = 0; register <= 2; register++) {
      List<Chain> chains = chains(f, register);
      check(chains.size() == 1 && chains.get(0).kind == Chain.TEMP,
          "inline-temp: r" + register + " should be a single TEMP chain, got " + chains);
    }
  }

  private static void testChainMultiUseLocal() {
    // 1 NEWTABLE s0; 2 MOVE s1 s0; 3 MOVE s2 s0; 4 RETURN s1 3
    Func f = new Func();
    f.add(iABC(NEWTABLE, 0, 0, 0));
    f.add(iABC(MOVE, 1, 0, 0));
    f.add(iABC(MOVE, 2, 0, 0));
    f.add(iABC(RETURN, 1, 3, 0));
    List<Chain> r0 = chains(f, 0);
    check(r0.size() == 1 && r0.get(0).kind == Chain.LOCAL,
        "multi-use: r0 should be LOCAL (2 reads), got " + r0);
    check(r0.get(0).begin == 1 && r0.get(0).end == 3,
        "multi-use: r0 range should be [1..3], got " + r0);
    check(chains(f, 1).get(0).kind == Chain.TEMP, "multi-use: r1 should be TEMP");
    check(chains(f, 2).get(0).kind == Chain.TEMP, "multi-use: r2 should be TEMP");
  }

  private static void testChainStatementGap() {
    // 1 LOADK s0; 2 GETGLOBAL s1; 3 CALL s1 (statement); 4 GETGLOBAL s1;
    // 5 MOVE s2 s0; 6 CALL s1 B=2 C=1; 7 RETURN
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(GETGLOBAL, 1, 0));
    f.add(iABC(CALL, 1, 1, 1));
    f.add(iABx(GETGLOBAL, 1, 0));
    f.add(iABC(MOVE, 2, 0, 0));
    f.add(iABC(CALL, 1, 2, 1));
    f.add(iABC(RETURN, 0, 1, 0));
    List<Chain> r0 = chains(f, 0);
    check(r0.size() == 1 && r0.get(0).kind == Chain.LOCAL,
        "gap: r0 crosses a call statement, should be LOCAL, got " + r0);
    List<Chain> r1 = chains(f, 1);
    check(r1.size() == 2 && count(r1, Chain.TEMP) == 2,
        "gap: r1 should split into 2 TEMP chains, got " + r1);
  }

  private static void testChainCrossBlock() {
    // 1 LOADK s0; 2 LOADK s1; 3 TEST s1; 4 JMP +1; 5 MOVE s2 s0 (branch); 6 RETURN
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABC(TEST, 1, 0, 0));
    f.add(iAsBx(JMP, 0, 1));
    f.add(iABC(MOVE, 2, 0, 0));
    f.add(iABC(RETURN, 0, 1, 0));
    List<Chain> r0 = chains(f, 0);
    check(r0.size() == 1 && r0.get(0).kind == Chain.LOCAL,
        "cross-block: r0 used in another block, should be LOCAL, got " + r0);
  }

  private static void testChainMultiDefJoin() {
    // 1 LOADK s0; 2 LOADK s1; 3 TEST s1; 4 JMP +1; 5 LOADK s0 (branch redefine);
    // 6 MOVE s2 s0 (join use); 7 RETURN
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABC(TEST, 1, 0, 0));
    f.add(iAsBx(JMP, 0, 1));
    f.add(iABx(LOADK, 0, 1));
    f.add(iABC(MOVE, 2, 0, 0));
    f.add(iABC(RETURN, 0, 1, 0));
    List<Chain> r0 = chains(f, 0);
    check(r0.size() == 1 && r0.get(0).kind == Chain.LOCAL && r0.get(0).defs.size() == 2,
        "multi-def: r0 defs on both paths should merge into one LOCAL, got " + r0);
    check(r0.get(0).begin == 1, "multi-def: r0 should begin at line 1, got " + r0);
  }

  private static void testChainCapture() {
    // 1 LOADK s0; 2 CLOSURE s1 (captures s0); 3 MOVE binding (phantom); 4 RETURN
    Func child = new Func();
    child.numUpvalues = 1;
    child.add(iABC(RETURN, 0, 1, 0));
    Func f = new Func();
    f.children.add(child);
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(CLOSURE, 1, 0));
    f.add(iABC(MOVE, 0, 0, 0));
    f.add(iABC(RETURN, 0, 1, 0));
    List<Chain> r0 = chains(f, 0);
    check(r0.size() == 1 && r0.get(0).kind == Chain.LOCAL && r0.get(0).captured,
        "capture: r0 should be a captured LOCAL, got " + r0);
  }

  private static void testChainForLoop() {
    // 1..3 LOADK s0..s2; 4 FORPREP (->6); 5 body LOADK s4; 6 FORLOOP (->5); 7 RETURN
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABx(LOADK, 2, 0));
    f.add(iAsBx(FORPREP, 0, 1));
    f.add(iABx(LOADK, 4, 0));
    f.add(iAsBx(FORLOOP, 0, -2));
    f.add(iABC(RETURN, 0, 1, 0));
    List<Chain> r0 = chains(f, 0);
    Chain init = firstOf(r0, Chain.TEMP);
    check(init != null && init.defs.get(0) == 1,
        "for: init load should be an inlinable TEMP, got " + r0);
    check(count(r0, Chain.LOOP) == 2, "for: r0 should have 2 LOOP chains (FORPREP+FORLOOP defs), got " + r0);
    check(chains(f, 1).get(0).kind == Chain.TEMP, "for: limit load should be TEMP");
    check(chains(f, 2).get(0).kind == Chain.TEMP, "for: step load should be TEMP");
    check(count(chains(f, 3), Chain.LOOP) == 1, "for: explicit loop var should be LOOP");
  }

  private static void testChainTestSet() {
    // 1 LOADK s0; 2 LOADK s1; 3 TESTSET s2 s0; 4 JMP +1; 5 MOVE s2 s1; 6 MOVE s3 s2; 7 RETURN s3 2
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABC(TESTSET, 2, 0, 1));
    f.add(iAsBx(JMP, 0, 1));
    f.add(iABC(MOVE, 2, 1, 0));
    f.add(iABC(MOVE, 3, 2, 0));
    f.add(iABC(RETURN, 3, 2, 0));
    List<Chain> r2 = chains(f, 2);
    check(r2.size() == 1 && r2.get(0).kind == Chain.TEMP && r2.get(0).defs.size() == 2,
        "testset: both arms should form one TEMP set-chain, got " + r2);
  }

  private static void testChainGenericForSetup() {
    // 1..3 LOADK s0..s2 (iterator triple); 4 JMP +1 (->6 TFORLOOP);
    // 5 body LOADK s5; 6 TFORLOOP s0 C=2; 7 JMP -3 (->5); 8 RETURN
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iABx(LOADK, 1, 0));
    f.add(iABx(LOADK, 2, 0));
    f.add(iAsBx(JMP, 0, 1));
    f.add(iABx(LOADK, 5, 0));
    f.add(iABC(TFORLOOP, 0, 0, 2));
    f.add(iAsBx(JMP, 0, -3));
    f.add(iABC(RETURN, 0, 1, 0));
    for(int register = 0; register <= 2; register++) {
      List<Chain> chains = chains(f, register);
      check(chains.size() == 1 && chains.get(0).kind == Chain.TEMP && chains.get(0).loopSetup,
          "generic-for: r" + register + " iterator slot should be an inlinable loopSetup TEMP, got " + chains);
    }
    check(count(chains(f, 3), Chain.LOOP) == 1, "generic-for: explicit var r3 should be LOOP");
    check(count(chains(f, 4), Chain.LOOP) == 1, "generic-for: explicit var r4 should be LOOP");
  }

  private static void testDominanceUnreachablePred() {
    // 1 LOADK s0; 2 JMP +1 (->4, skipping line 3);
    // 3 unreachable JMP +0 (->4); 4 RETURN. Line 3 is a dead predecessor of
    // the block at line 4; it must not strip line 1's block from 4's
    // dominators.
    Func f = new Func();
    f.add(iABx(LOADK, 0, 0));
    f.add(iAsBx(JMP, 0, 1));
    f.add(iAsBx(JMP, 0, 0));
    f.add(iABC(RETURN, 0, 1, 0));
    LFunction lf = parse(f);
    Code code = new Code(lf);
    ControlFlowGraph cfg = new ControlFlowGraph(lf, code);
    BasicBlock entry = cfg.blockAt(1);
    BasicBlock ret = cfg.blockAt(4);
    check(cfg.dominates(entry, ret),
        "dominance: entry must dominate the return block despite an unreachable predecessor");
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
