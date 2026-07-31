package unluac.decompile.block;

import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.statement.Statement;
import unluac.parse.LFunction;

public class Break extends Block {

  public final int target;
  /** True for a break synthesized from a 5.2-style collapsed
   * `if cond then break end` (no JMP instruction of its own); exempt from
   * the stale-break cleanup, which only applies to JMP-derived breaks. */
  public boolean synthetic = false;

  public Break(LFunction function, int line, int target) {
    super(function, line, line);
    this.target = target;
  }

  @Override
  public void addStatement(Statement statement) {
    throw new IllegalStateException();
  }

  @Override
  public boolean isContainer() {
    return false;
  }
  
  @Override
  public boolean breakable() {
    return false;
  }
  
  @Override
  public boolean isUnprotected() {
    //Actually, it is unprotected, but not really a block
    return false;
  }

  @Override
  public int getLoopback() {
    throw new IllegalStateException();
  }

  @Override
  public int localReadCount(unluac.decompile.Declaration decl) {
    // Reads nothing; the control transfer itself is reported via mayBreak().
    return 0;
  }

  @Override
  public boolean mayBreak() {
    return true;
  }

  @Override
  public void print(Decompiler d, Output out) {
    out.print("do break end");
  }
  
  @Override
  public void printTail(Decompiler d, Output out) {
    out.print("break");
  }
  
}
