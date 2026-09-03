package unluac.decompile.branch;

import unluac.decompile.Registers;
import unluac.decompile.expression.BinaryExpression;
import unluac.decompile.expression.Expression;
import unluac.decompile.expression.UnaryExpression;

/**
 * A Lua 5.4 comparison of a register against a fixed operand: EQK (a constant
 * from the constant table) and EQI/LTI/LEI/GTI/GEI (a signed immediate).
 * Unlike {@link LTNode}/{@link LENode}, the operand order is fixed by the
 * opcode (luac already swapped {@code 5 < a} into {@code GTI a 5}), so no
 * transposition heuristics apply.
 */
public class CompareKNode extends Branch {

  private final int register;
  private final Expression constant;
  private final String op;
  private final boolean invert;
  
  public CompareKNode(int register, Expression constant, String op, boolean invert, int line, int begin, int end) {
    super(line, begin, end);
    this.register = register;
    this.constant = constant;
    this.op = op;
    this.invert = invert;
  }
  
  @Override
  public Branch invert() {
    return new CompareKNode(register, constant, op, !invert, line, end, begin);
  }

  @Override
  public int getRegister() {
    return -1;
  }
  
  @Override
  public Expression asExpression(Registers r) {
    Expression left = r.getExpression(register, line);
    if(op.equals("==")) {
      return new BinaryExpression(invert ? "~=" : "==", left, constant, Expression.PRECEDENCE_COMPARE, Expression.ASSOCIATIVITY_LEFT);
    }
    Expression rtn = new BinaryExpression(op, left, constant, Expression.PRECEDENCE_COMPARE, Expression.ASSOCIATIVITY_LEFT);
    if(invert) {
      rtn = new UnaryExpression("not ", rtn, Expression.PRECEDENCE_UNARY);
    }
    return rtn;
  }
  
  @Override
  public void useExpression(Expression expression) {
    /* Do nothing */
  }
  
  @Override
  public String toString() {
    return "CompareKNode[register=" + register + ";op=" + op + ";invert=" + invert + ";line=" + line + ";begin=" + begin + ";end=" + end + "]";
  }
  
}
