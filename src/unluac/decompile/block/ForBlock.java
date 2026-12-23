package unluac.decompile.block;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import unluac.Version;
import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.Registers;
import unluac.decompile.expression.Expression;
import unluac.decompile.statement.Statement;
import unluac.parse.LFunction;

public class ForBlock extends Block {

  private final int register;
  private final Registers r;
  private final List<Statement> statements;
  private Expression initial;
  private Expression limit;
  private Expression step;

  public ForBlock(LFunction function, int begin, int end, int register, Registers r) {
    super(function, begin, end);
    this.register = register;
    this.r = r;
    statements = new ArrayList<Statement>(end - begin + 1);
  }

  @Override
  public int scopeEnd() {
    return end - 2;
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
  public boolean breakable() {
    return true;
  }

  @Override
  public boolean isContainer() {
    return true;
  }

  @Override
  public boolean isUnprotected() {
    return false;
  }

  @Override
  public int getLoopback() {
    throw new IllegalStateException();
  }

  @Override
  public void resolve() {
    if(function.header.version == Version.LUA50) {
      initial = r.getValue(register, begin - 2);
    } else {
      initial = r.getValue(register, begin - 1);
    }
    limit = r.getValue(register + 1, begin - 1);
    step = r.getValue(register + 2, begin - 1);
  }

  // ==== Optimizer fold hooks ====
  // The initial/limit/step expressions are evaluated exactly once, at loop
  // entry, before anything else in the loop -- head-position rules apply. The
  // body re-executes every iteration, so any body read of the incoming value
  // forbids the fold entirely (the definition it would delete is observed
  // again on each pass): the block is opaque unless the body provably never
  // reads what the local held at loop entry.

  @Override
  public int localReadCount(Declaration decl) {
    if(Statement.sequenceIncomingReadCount(statements, decl) != 0) return -1;
    return initial.localReadCount(decl) + limit.localReadCount(decl) + step.localReadCount(decl);
  }

  @Override
  public Declaration getHeadLocal() {
    return initial.getHeadLocal();
  }

  @Override
  public boolean pureLeftContext(Declaration decl) {
    Expression[] bounds = {initial, limit, step};
    for(Expression bound : bounds) {
      if(bound.localReadCount(decl) > 0) {
        return bound.pureLeftContext(decl);
      }
      if(!bound.isPure()) return false;
    }
    return true;
  }

  @Override
  public void replaceLocalUse(Declaration decl, Expression replacement) {
    initial = initial.replaceLocal(decl, replacement);
    limit = limit.replaceLocal(decl, replacement);
    step = step.replaceLocal(decl, replacement);
  }

  @Override
  public boolean conditionReads(Declaration decl) {
    return initial.localReadCount(decl) + limit.localReadCount(decl) + step.localReadCount(decl) > 0;
  }

  @Override
  public List<Declaration> getLoopVariables() {
    int variable = function.header.version == Version.LUA50 ? register : register + 3;
    return Collections.singletonList(r.getDeclaration(variable, begin - 1));
  }

  @Override
  public void print(Decompiler d, Output out) {
    out.print("for ");
    out.print(getLoopVariables().get(0).name);
    out.print(" = ");
    initial.print(d, out);
    out.print(", ");
    limit.print(d, out);
    if(!step.isInteger() || step.asInteger() != 1) {
      out.print(", ");
      step.print(d, out);
    }
    out.print(" do");
    out.println();
    out.indent();
    Statement.printSequence(d, out, statements);
    out.dedent();
    out.print("end");
  }

}
