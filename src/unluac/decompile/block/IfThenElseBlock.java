package unluac.decompile.block;

import java.util.ArrayList;
import java.util.List;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.Registers;
import unluac.decompile.branch.Branch;
import unluac.decompile.expression.Expression;
import unluac.decompile.statement.Statement;
import unluac.parse.LFunction;

public class IfThenElseBlock extends Block {

  private final Branch branch;
  private final int loopback;
  private final Registers r;
  private final List<Statement> statements;
  private final boolean emptyElse;
  private Expression condition;
  public ElseEndBlock partner;
  
  public IfThenElseBlock(LFunction function, Branch branch, int loopback, boolean emptyElse, Registers r) {
    super(function, branch.begin, branch.end);
    this.branch = branch;
    this.loopback = loopback;
    this.emptyElse = emptyElse;
    this.r = r;
    statements = new ArrayList<Statement>(branch.end - branch.begin + 1);
  }
  
  @Override
  public int compareTo(Block block) {
    if(block == partner) {
      return -1;
    } else {
      return super.compareTo(block);
    }
  }  
  
  @Override
  public boolean breakable() {
    return false;
  }
  
  @Override
  public boolean isContainer() {
    return true;
  }
  
  @Override
  public void addStatement(Statement statement) {
    statements.add(statement);
  }

  @Override
  public List<Statement> getStatements() {
    return statements;
  }

  @Override
  public int scopeEnd() {
    return end - 2;
  }
  
  @Override
  public boolean isUnprotected() {
    return true;
  }
  
  @Override
  public int getLoopback() {
    return loopback;
  }

  @Override
  public void resolve() {
    condition = branch.asExpression(r);
  }

  public Expression getCondition() {
    return condition;
  }

  /**
   * Whether the "then" is empty: the jump over the else block is then the
   * only thing in it, and is falsely detected as a break.
   */
  public boolean isThenEmpty() {
    return statements.isEmpty()
      || statements.size() == 1 && statements.get(0) instanceof Break && ((Break) statements.get(0)).target == loopback;
  }

  // ==== Optimizer fold hooks ====
  // Same head-position rules as IfThenEndBlock: a fold deletes the definition
  // above, so the then-body must provably never read the local. The else
  // branch is the partner ElseEndBlock -- a *sibling* statement in the same
  // list; its reads are accounted for separately when the Optimizer's
  // deadness scan reaches it.

  @Override
  public int localReadCount(Declaration decl) {
    if(Statement.sequenceIncomingReadCount(statements, decl) != 0) return -1;
    return condition.localReadCount(decl);
  }

  @Override
  public Declaration getHeadLocal() {
    return condition.getHeadLocal();
  }

  @Override
  public boolean pureLeftContext(Declaration decl) {
    return condition.pureLeftContext(decl);
  }

  @Override
  public void replaceLocalUse(Declaration decl, Expression replacement) {
    condition = condition.replaceLocal(decl, replacement);
  }

  @Override
  public boolean mayBreak() {
    return Statement.sequenceMayBreak(statements);
  }

  @Override
  public void print(Decompiler d, Output out) {
    out.print("if ");
    condition.print(d, out);
    out.print(" then");
    out.println();
    out.indent();
    if(!isThenEmpty()) {
      Statement.printSequence(d, out, statements);
    }
    out.dedent();
    if(emptyElse) {
      out.println("else");
      out.println("end");
    }
  }
  
}
