package unluac.decompile.block;

import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.statement.Statement;
import unluac.parse.LFunction;

/** The {@code ::name::} at the end of a loop's body; see {@link Goto}. */
public class Label extends Block {

  private final String name;

  public Label(LFunction function, int line, String name) {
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
  public void print(Decompiler d, Output out) {
    out.print("::");
    out.print(name);
    out.print("::");
  }

}
