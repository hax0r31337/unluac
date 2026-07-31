package unluac.decompile.analysis;

import java.util.ArrayList;
import java.util.List;

/**
 * A maximal straight-line run of instructions: control enters only at
 * {@link #begin} and leaves only after the last real instruction of the
 * block. Lines are 1-based, matching {@link unluac.decompile.Code}. The
 * range may include phantom lines (inline upvalue bindings after CLOSURE,
 * SETLIST's extra data word, EXTRAARG) -- those are data, not instructions,
 * and are flagged by {@link ControlFlowGraph#isPhantom}.
 */
public class BasicBlock {

  /** Position of this block in {@link ControlFlowGraph#blocks} (program order). */
  public final int index;
  /** First line of the block, inclusive. */
  public final int begin;
  /** Last line of the block, inclusive. Set once construction finishes. */
  public int end;

  public final List<BasicBlock> successors = new ArrayList<BasicBlock>(2);
  public final List<BasicBlock> predecessors = new ArrayList<BasicBlock>(2);

  BasicBlock(int index, int begin) {
    this.index = index;
    this.begin = begin;
    this.end = begin;
  }

  public boolean contains(int line) {
    return begin <= line && line <= end;
  }

  @Override
  public String toString() {
    StringBuilder b = new StringBuilder();
    b.append("B").append(index).append("[").append(begin).append("..").append(end).append("] ->");
    for(BasicBlock succ : successors) {
      b.append(" B").append(succ.index);
    }
    return b.toString();
  }

}
