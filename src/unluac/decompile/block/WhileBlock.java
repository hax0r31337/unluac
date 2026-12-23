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

public class WhileBlock extends Block {

  private final Branch branch;
  private final int loopback;
  private final Registers r;
  private final List<Statement> statements;
  private Expression condition;
  
  public WhileBlock(LFunction function, Branch branch, int loopback, Registers r) {
    super(function, branch.begin, branch.end);
    this.branch = branch;
    this.loopback = loopback;
    this.r = r;
    statements = new ArrayList<Statement>(branch.end - branch.begin + 1);
  }

  /** Replaces an endless loop by one with the given (resolved) condition. */
  public WhileBlock(AlwaysLoop loop, Expression condition, List<Statement> statements) {
    super(loop.function, loop.begin, loop.end);
    this.branch = null;
    this.loopback = loop.getLoopback();
    this.r = null;
    this.statements = new ArrayList<Statement>(statements);
    this.condition = condition;
  }
  
  @Override
  public int scopeEnd() {
    return end - 2;
  }
  
  @Override
  public boolean breakable() {
    return true;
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

  // Deliberately NO Optimizer fold hooks (this block stays opaque): a while
  // condition is re-evaluated on every iteration, so folding a definition
  // from before the loop into it would re-execute the definition's value each
  // pass -- a semantic change. (Same for RepeatBlock.)

  @Override
  public boolean conditionReads(Declaration decl) {
    return condition.localReadCount(decl) > 0;
  }

  @Override
  public void print(Decompiler d, Output out) {
    out.print("while ");
    condition.print(d, out);
    out.print(" do");
    out.println();
    out.indent();
    Statement.printSequence(d, out, statements);
    out.dedent();
    out.print("end");
  }
  
}