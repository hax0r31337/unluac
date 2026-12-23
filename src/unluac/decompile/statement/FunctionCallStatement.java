package unluac.decompile.statement;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.expression.Expression;
import unluac.decompile.expression.FunctionCall;

public class FunctionCallStatement extends Statement {

  private FunctionCall call;

  public FunctionCallStatement(FunctionCall call) {
    this.call = call;
  }

  @Override
  public void print(Decompiler d, Output out) {
    call.print(d, out);
  }

  @Override
  public boolean beginsWithParen() {
    return call.beginsWithParen();
  }

  @Override
  public boolean isMultiline() {
    return call.isMultiline();
  }

  @Override
  public int localReadCount(Declaration decl) {
    return call.localReadCount(decl);
  }

  @Override
  public Declaration getHeadLocal() {
    return call.getHeadLocal();
  }

  @Override
  public boolean pureLeftContext(Declaration decl) {
    return call.pureLeftContext(decl);
  }

  @Override
  public void replaceLocalUse(Declaration decl, Expression replacement) {
    call = (FunctionCall) call.replaceLocal(decl, replacement);
  }

}
