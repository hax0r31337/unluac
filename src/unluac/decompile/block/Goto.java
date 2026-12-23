package unluac.decompile.block;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.statement.Statement;
import unluac.parse.LFunction;

/** {@code goto name}, for a jump to the end of an enclosing loop's body. */
public class Goto extends Block {

  private final String name;

  public Goto(LFunction function, int line, String name) {
    super(function, line, line);
    this.name = name;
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
    return 0;
  }

  @Override
  public boolean mayBreak() {
    return true;
  }

  @Override
  public void print(Decompiler d, Output out) {
    out.print("goto ");
    out.print(name);
  }

}
