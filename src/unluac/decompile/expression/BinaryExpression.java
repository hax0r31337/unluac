package unluac.decompile.expression;

import unluac.decompile.Decompiler;
import unluac.decompile.Output;

public class BinaryExpression extends Expression {

  private final String op;
  private final Expression left;
  private final Expression right;
  private final int associativity;
  
  public BinaryExpression(String op, Expression left, Expression right, int precedence, int associativity) {
    super(precedence);
    this.op = op;
    this.left = left;
    this.right = right;
    this.associativity = associativity;
  }

  @Override
  public boolean isUngrouped() {
    return !beginsWithParen();
  }
  
  @Override
  public int getConstantIndex() {
    return Math.max(left.getConstantIndex(), right.getConstantIndex());
  }

  @Override
  public int localReadCount(unluac.decompile.Declaration decl) {
    return left.localReadCount(decl) + right.localReadCount(decl);
  }

  @Override
  public unluac.decompile.Declaration getHeadLocal() {
    return left.getHeadLocal();
  }

  @Override
  public boolean isPure() {
    return left.isPure() && right.isPure();
  }

  @Override
  public boolean pureLeftContext(unluac.decompile.Declaration decl) {
    if(left.localReadCount(decl) > 0) {
      return left.pureLeftContext(decl);
    }
    return left.isPure() && right.pureLeftContext(decl);
  }

  @Override
  public Expression replaceLocal(unluac.decompile.Declaration decl, Expression replacement) {
    Expression newLeft = left.replaceLocal(decl, replacement);
    Expression newRight = right.replaceLocal(decl, replacement);
    if(newLeft == left && newRight == right) return this;
    return new BinaryExpression(op, newLeft, newRight, precedence, associativity);
  }
  
  @Override
  public boolean beginsWithParen() {
    return leftGroup() || left.beginsWithParen();
  }
  
  @Override
  public void print(Decompiler d, Output out) {
    final boolean leftGroup = leftGroup();
    final boolean rightGroup = rightGroup();
    if(leftGroup) out.print("(");
    left.print(d, out);
    if(leftGroup) out.print(")");
    out.print(" ");
    out.print(op);
    out.print(" ");
    if(rightGroup) out.print("(");
    right.print(d, out);
    if(rightGroup) out.print(")");
  }
  
  private boolean leftGroup() {
    return precedence > left.precedence || (precedence == left.precedence && associativity == ASSOCIATIVITY_RIGHT);
  }
  
  private boolean rightGroup() {
    return precedence > right.precedence || (precedence == right.precedence && associativity == ASSOCIATIVITY_LEFT);
  }
  
}
