package unluac.decompile.expression;

import unluac.decompile.Decompiler;
import unluac.decompile.Output;

public class UnaryExpression extends Expression {

  private final String op;
  private final Expression expression;
  
  public UnaryExpression(String op, Expression expression, int precedence) {
    super(precedence);
    this.op = op;
    this.expression = expression;
  }

  @Override
  public boolean isUngrouped() {
    return true;
  }
  
  @Override
  public boolean isNegation() {
    return op.equals("not ");
  }

  @Override
  public Expression negate() {
    return isNegation() ? expression : super.negate();
  }

  @Override
  public boolean isMultiline() {
    return expression.isMultiline();
  }

  @Override
  public int getConstantIndex() {
    return expression.getConstantIndex();
  }

  @Override
  public int localReadCount(unluac.decompile.Declaration decl) {
    return expression.localReadCount(decl);
  }

  @Override
  public unluac.decompile.Declaration getHeadLocal() {
    return expression.getHeadLocal();
  }

  @Override
  public boolean isPure() {
    return expression.isPure();
  }

  @Override
  public boolean pureLeftContext(unluac.decompile.Declaration decl) {
    return expression.pureLeftContext(decl);
  }

  @Override
  public Expression replaceLocal(unluac.decompile.Declaration decl, Expression replacement) {
    Expression newExpr = expression.replaceLocal(decl, replacement);
    if(newExpr == expression) return this;
    return new UnaryExpression(op, newExpr, precedence);
  }
  
  @Override
  public void print(Decompiler d, Output out) {
    out.print(op);
    if(precedence > expression.precedence) out.print("(");
    expression.print(d, out);
    if(precedence > expression.precedence) out.print(")");
  }
  
}
