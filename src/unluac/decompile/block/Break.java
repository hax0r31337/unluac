package unluac.decompile.block;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.statement.Statement;
import unluac.parse.LFunction;

public class Break extends Block {

  public Break(LFunction function, int line) {
    super(function, line, line);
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
  public int localReadCount(Declaration decl) {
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
