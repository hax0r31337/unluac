package unluac.decompile.target;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;

abstract public class Target {

  abstract public void print(Decompiler d, Output out);
  
  abstract public void printMethod(Decompiler d, Output out);
  
  public boolean isDeclaration(Declaration decl) {
    return false;
  }
  
  public boolean isLocal() {
    return false;
  }
  
  public int getIndex() {
    throw new IllegalStateException();
  }
  
  public boolean isFunctionName() {
    return true;
  }

  public boolean beginsWithParen() {
    return false;
  }

  /**
   * The number of times the given local is read within this target (only table
   * targets read anything; a plain variable target is a pure write). See
   * unluac.decompile.Optimizer.
   */
  public int localReadCount(Declaration decl) {
    return 0;
  }

  /**
   * The local referenced by this target's first-evaluated leaf, if any (the
   * table expression of a table target). A plain variable target evaluates
   * nothing, so returns {@code null}.
   */
  public Declaration getHeadLocal() {
    return null;
  }

}
