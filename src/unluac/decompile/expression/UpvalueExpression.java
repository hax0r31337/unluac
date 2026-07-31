package unluac.decompile.expression;

import unluac.decompile.Decompiler;
import unluac.decompile.Output;

/**
 * A read of one of this function's upvalues. The Optimizer's leaf defaults are
 * sound here: an upvalue is a variable of an *enclosing* function, never one of
 * this function's own Declarations, so it reads no local (localReadCount 0);
 * and moving the read past the statements the Optimizer crosses is safe
 * because those are all side-effect-free local assignments, which cannot write
 * an upvalue (upvalue writes require a SETUPVAL target or a call, neither of
 * which is crossable).
 */
public class UpvalueExpression extends Expression {

  private final String name;
  
  public UpvalueExpression(String name) {
    super(PRECEDENCE_ATOMIC);
    this.name = name;
  }

  @Override
  public int getConstantIndex() {
    return -1;
  }
  
  @Override
  public boolean isDotChain() {
    return true;
  }
  
  @Override
  public void print(Decompiler d, Output out) {
    out.print(name);
  }
  
  @Override
  public boolean isBrief() {
    return true;
  }
  
  @Override
  public boolean isEnvironmentTable(Decompiler d) {
    return d.getVersion().isEnvironmentTable(name);
  }
  
}
