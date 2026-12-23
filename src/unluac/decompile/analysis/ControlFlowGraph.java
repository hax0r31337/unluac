package unluac.decompile.analysis;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import unluac.Version;
import unluac.decompile.Code;
import unluac.decompile.Op;
import unluac.parse.LFunction;

/**
 * Basic blocks over a function's bytecode with successor/predecessor edges.
 * Version-aware through the existing {@link Op}/{@link Code} abstractions:
 * conditional skips (EQ/LT/LE/TEST/TESTSET/TEST50, LOADBOOL with C != 0),
 * jumps, numeric and generic for-loop structure, and terminal instructions
 * (RETURN/TAILCALL) all contribute edges.
 *
 * Phantom lines -- codepoints that carry no source-level semantics: the
 * MOVE/GETUPVAL upvalue bindings after CLOSURE in Lua 5.0/5.1, the raw count
 * word after SETLIST with C == 0, EXTRAARG after LOADKX, and the mechanical
 * RETURN paired with a TAILCALL -- are attributed to the containing block but
 * excluded from flow computation; see {@link #isPhantom}.
 */
public class ControlFlowGraph {

  private static final int[] NONE = new int[0];

  /** Blocks in program order; the entry block is first. */
  public final List<BasicBlock> blocks;
  public final int length;

  private final BasicBlock[] blockOfLine;
  private final boolean[] phantom;
  private final LFunction function;
  private final Code code;
  /** True for versions where TFORLOOP is a 5.2/5.3-style back-jump (A_sBx)
   * rather than a 5.0/5.1-style conditional skip over the following JMP. */
  private final boolean tforBackJump;
  /** Lua 5.4: FORPREP falls into the body or jumps past FORLOOP; NEWTABLE
   * and k-flagged SETLIST carry an EXTRAARG; MMBIN* and VARARGPREP are inert. */
  private final boolean v54;

  public ControlFlowGraph(LFunction function, Code code) {
    this.function = function;
    this.code = code;
    this.length = code.length();
    Version version = function.header.version;
    this.tforBackJump = version.getTForTarget() == Op.TFORCALL;
    this.v54 = version.usesConstantFlag();
    this.phantom = findPhantoms();
    this.blockOfLine = new BasicBlock[length + 1];
    this.blocks = Collections.unmodifiableList(build());
  }

  /** A line that is data (never executed), attributed to the instruction before it. */
  public boolean isPhantom(int line) {
    return phantom[line];
  }

  public BasicBlock blockAt(int line) {
    return blockOfLine[line];
  }

  /**
   * The lines control may reach directly after executing {@code line}
   * (which must not be a phantom). Fallthrough steps over phantom lines.
   * Successors past the end of the code are omitted.
   */
  public int[] successors(int line) {
    int[] targets;
    switch(code.op(line)) {
      case JMP:
      case TFORPREP:
        targets = new int[] {line + 1 + code.offset(line)};
        break;
      case FORPREP:
        if(v54) {
          // Enters the body, or exits past the FORLOOP when the loop is empty.
          targets = new int[] {nextReal(line), line + 2 + code.offset(line)};
        } else {
          targets = new int[] {line + 1 + code.offset(line)};
        }
        break;
      case FORLOOP:
        targets = new int[] {nextReal(line), line + 1 + code.offset(line)};
        break;
      case TFORLOOP:
        if(tforBackJump) {
          targets = new int[] {nextReal(line), line + 1 + code.offset(line)};
        } else {
          // 5.0/5.1: falls through to the loop's back JMP, or skips it.
          targets = new int[] {line + 1, line + 2};
        }
        break;
      case EQ:
      case LT:
      case LE:
      case EQK:
      case EQI:
      case LTI:
      case LEI:
      case GTI:
      case GEI:
      case TEST:
      case TESTSET:
      case TEST50:
        // Conditionally skips the following JMP.
        targets = new int[] {line + 1, line + 2};
        break;
      case LOADBOOL:
      case LFALSESKIP:
        if(code.isLoadBoolSkip(line)) {
          targets = new int[] {line + 2};
        } else {
          targets = new int[] {nextReal(line)};
        }
        break;
      case RETURN:
      case RETURN0:
      case RETURN1:
      case TAILCALL:
        targets = NONE;
        break;
      default:
        targets = new int[] {nextReal(line)};
        break;
    }
    int valid = 0;
    for(int target : targets) {
      if(target >= 1 && target <= length) valid++;
    }
    if(valid == targets.length) return targets;
    int[] result = new int[valid];
    int i = 0;
    for(int target : targets) {
      if(target >= 1 && target <= length) result[i++] = target;
    }
    return result;
  }

  /** The next non-phantom line after {@code line} (may exceed the code length). */
  private int nextReal(int line) {
    line++;
    while(line <= length && phantom[line]) {
      line++;
    }
    return line;
  }

  private boolean[] findPhantoms() {
    boolean[] phantom = new boolean[length + 1];
    boolean inlineUpvalues = function.header.version.usesInlineUpvalueDeclarations();
    for(int line = 1; line <= length; line++) {
      if(phantom[line]) continue;
      switch(code.op(line)) {
        case CLOSURE:
          if(inlineUpvalues) {
            LFunction child = function.functions[code.Bx(line)];
            for(int i = 1; i <= child.numUpvalues && line + i <= length; i++) {
              phantom[line + i] = true;
            }
          }
          break;
        case SETLIST:
          if((v54 ? code.k(line) != 0 : code.C(line) == 0) && line + 1 <= length) {
            phantom[line + 1] = true;
          }
          break;
        case NEWTABLE:
          if(v54 && line + 1 <= length && code.op(line + 1) == Op.EXTRAARG) {
            phantom[line + 1] = true;
          }
          break;
        case LOADKX:
          if(line + 1 <= length) {
            phantom[line + 1] = true;
          }
          break;
        case MMBIN:
        case MMBINI:
        case MMBINK:
        case VARARGPREP:
          phantom[line] = true;
          break;
        case TAILCALL:
          // The paired RETURN only forwards the tailcall's results; its open
          // (B == 0) operand range must not read as uses of the argument
          // registers, or each one becomes a spurious use-only local chain.
          if(line + 1 <= length && code.op(line + 1) == Op.RETURN) {
            phantom[line + 1] = true;
          }
          break;
        default:
          break;
      }
    }
    return phantom;
  }

  private List<BasicBlock> build() {
    boolean[] leader = new boolean[length + 2];
    leader[1] = true;
    for(int line = 1; line <= length; line++) {
      if(phantom[line]) continue;
      int[] succ = successors(line);
      int fallthrough = nextReal(line);
      if(succ.length == 1 && succ[0] == fallthrough) continue;
      for(int target : succ) {
        leader[target] = true;
      }
      if(fallthrough <= length) {
        leader[fallthrough] = true;
      }
    }
    List<BasicBlock> blocks = new ArrayList<BasicBlock>();
    BasicBlock current = null;
    for(int line = 1; line <= length; line++) {
      // A phantom never starts a block, except that the entry block must
      // begin at line 1 (5.4 vararg functions open with a VARARGPREP).
      if(leader[line] && (!phantom[line] || current == null)) {
        current = new BasicBlock(blocks.size(), line);
        blocks.add(current);
      }
      current.end = line;
      blockOfLine[line] = current;
    }
    for(BasicBlock block : blocks) {
      int last = lastReal(block);
      if(last < block.begin) continue;
      for(int target : successors(last)) {
        BasicBlock succ = blockOfLine[target];
        block.successors.add(succ);
        succ.predecessors.add(block);
      }
    }
    return blocks;
  }

  private java.util.BitSet[] dominators;

  /** Whether every path from the entry to {@code b} passes through {@code a}. */
  public boolean dominates(BasicBlock a, BasicBlock b) {
    if(dominators == null) {
      computeDominators();
    }
    return dominators[b.index].get(a.index);
  }

  /** Whether control can reach the block from the function's entry. */
  public boolean isReachable(BasicBlock block) {
    // An unreachable block has an empty dominator set.
    return dominates(block, block);
  }

  private void computeDominators() {
    int count = blocks.size();
    boolean[] reachable = new boolean[count];
    java.util.ArrayDeque<BasicBlock> queue = new java.util.ArrayDeque<BasicBlock>();
    if(count > 0) {
      reachable[0] = true;
      queue.add(blocks.get(0));
    }
    while(!queue.isEmpty()) {
      for(BasicBlock succ : queue.poll().successors) {
        if(!reachable[succ.index]) {
          reachable[succ.index] = true;
          queue.add(succ);
        }
      }
    }
    dominators = new java.util.BitSet[count];
    java.util.BitSet all = new java.util.BitSet(count);
    all.set(0, count);
    for(int i = 0; i < count; i++) {
      if(i == 0) {
        dominators[0] = new java.util.BitSet(count);
        dominators[0].set(0);
      } else {
        // Unreachable blocks are dominated by nothing meaningful; leave their
        // set empty so a dominates() query against them is safely false, and
        // so they never poison a reachable successor's intersection below.
        dominators[i] = reachable[i] ? (java.util.BitSet) all.clone() : new java.util.BitSet(count);
      }
    }
    boolean changed = true;
    while(changed) {
      changed = false;
      for(BasicBlock block : blocks) {
        if(block.index == 0 || !reachable[block.index]) continue;
        java.util.BitSet updated = null;
        for(BasicBlock pred : block.predecessors) {
          // Only reachable predecessors constrain the dominator set; an
          // unreachable predecessor (e.g. a dead block left by break/goto
          // restructuring) carries no path from the entry.
          if(!reachable[pred.index]) continue;
          if(updated == null) {
            updated = (java.util.BitSet) dominators[pred.index].clone();
          } else {
            updated.and(dominators[pred.index]);
          }
        }
        if(updated == null) {
          updated = new java.util.BitSet(count);
        }
        updated.set(block.index);
        if(!updated.equals(dominators[block.index])) {
          dominators[block.index] = updated;
          changed = true;
        }
      }
    }
  }

  /** The last non-phantom line of the block, or begin - 1 if none. */
  private int lastReal(BasicBlock block) {
    int line = block.end;
    while(line >= block.begin && phantom[line]) {
      line--;
    }
    return line;
  }

}
