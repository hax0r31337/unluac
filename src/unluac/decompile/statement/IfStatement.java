package unluac.decompile.statement;

import java.util.List;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.expression.Expression;

/**
 * A complete if-then[-else] statement. Reconstruction from bytecode yields
 * IfThenEndBlock, or a sibling pair of IfThenElseBlock and ElseEndBlock;
 * {@link unluac.decompile.Restructurer} lowers both to this form, which is not
 * tied to bytecode lines and so can be freely rearranged.
 */
public class IfStatement extends Statement {

  public Expression condition;
  public List<Statement> thenBody;
  /** Never empty; {@code null} if there is no else branch. */
  public List<Statement> elseBody;

  public IfStatement(Expression condition, List<Statement> thenBody, List<Statement> elseBody) {
    this.condition = condition;
    this.thenBody = thenBody;
    this.elseBody = elseBody;
  }

  /** The nested statement if the else branch prints as {@code elseif}, or null. */
  public IfStatement getElseIf() {
    if(elseBody != null && elseBody.size() == 1 && elseBody.get(0) instanceof IfStatement) {
      return (IfStatement) elseBody.get(0);
    }
    return null;
  }

  @Override
  public boolean isMultiline() {
    return true;
  }

  @Override
  public boolean conditionReads(Declaration decl) {
    return condition.localReadCount(decl) > 0;
  }

  @Override
  public boolean mayBreak() {
    return sequenceMayBreak(thenBody) || (elseBody != null && sequenceMayBreak(elseBody));
  }

  @Override
  public void print(Decompiler d, Output out) {
    IfStatement arm = this;
    out.print("if ");
    while(true) {
      arm.condition.print(d, out);
      out.println(" then");
      out.indent();
      printSequence(d, out, arm.thenBody);
      out.dedent();
      IfStatement next = arm.getElseIf();
      if(next == null) break;
      out.print("elseif ");
      arm = next;
    }
    if(arm.elseBody != null) {
      out.println("else");
      out.indent();
      printSequence(d, out, arm.elseBody);
      out.dedent();
    }
    out.print("end");
  }

}
