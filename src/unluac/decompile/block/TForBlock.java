package unluac.decompile.block;

import java.util.ArrayList;
import java.util.List;

import unluac.Version;
import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.Registers;
import unluac.decompile.expression.Expression;
import unluac.decompile.statement.Statement;
import unluac.parse.LFunction;

public class TForBlock extends Block {

  private final int register;
  private final int length;
  private final Registers r;
  private final List<Statement> statements;
  private final List<Expression> iterators = new ArrayList<Expression>(3);

  public TForBlock(LFunction function, int begin, int end, int register, int length, Registers r) {
    super(function, begin, end);
    this.register = register;
    this.length = length;
    this.r = r;
    statements = new ArrayList<Statement>(end - begin + 1);
  }

  @Override
  public int scopeEnd() {
    return end - 3;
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
    return false;
  }

  @Override
  public int getLoopback() {
    throw new IllegalStateException();
  }

  @Override
  public void resolve() {
    // The iterator/state/control triple; a multi-value expression (a call or
    // vararg) supplies every remaining slot, so the list stops there.
    Expression value = r.getValue(register, begin - 1);
    iterators.add(value);
    if(!value.isMultiple()) {
      value = r.getValue(register + 1, begin - 1);
      iterators.add(value);
      if(!value.isMultiple()) {
        iterators.add(r.getValue(register + 2, begin - 1));
      }
    }
  }

  // ==== Optimizer fold hooks ====
  // Like ForBlock: the iterator triple is evaluated exactly once, at loop
  // entry, in head position. Body reads of the incoming value recur every
  // iteration and forbid the fold, so the block is opaque unless the body
  // provably never reads what the local held at loop entry.

  @Override
  public int localReadCount(Declaration decl) {
    if(Statement.sequenceIncomingReadCount(statements, decl) != 0) return -1;
    int count = 0;
    for(Expression iterator : iterators) {
      count += iterator.localReadCount(decl);
    }
    return count;
  }

  @Override
  public Declaration getHeadLocal() {
    return iterators.get(0).getHeadLocal();
  }

  @Override
  public boolean pureLeftContext(Declaration decl) {
    for(Expression iterator : iterators) {
      if(iterator.localReadCount(decl) > 0) {
        return iterator.pureLeftContext(decl);
      }
      if(!iterator.isPure()) return false;
    }
    return true;
  }

  @Override
  public void replaceLocalUse(Declaration decl, Expression replacement) {
    for(int i = 0; i < iterators.size(); i++) {
      iterators.set(i, iterators.get(i).replaceLocal(decl, replacement));
    }
  }

  @Override
  public void print(Decompiler d, Output out) {
    out.print("for ");
    if(function.header.version == Version.LUA50) {
      r.getTarget(register + 2, begin - 1).print(d, out);
      for(int r1 = register + 3; r1 <= register + 2 + length; r1++) {
        out.print(", ");
        r.getTarget(r1, begin - 1).print(d, out);
      }
    } else {
      r.getTarget(register + 3, begin - 1).print(d, out);
      for(int r1 = register + 4; r1 <= register + 2 + length; r1++) {
        out.print(", ");
        r.getTarget(r1, begin - 1).print(d, out);
      }
    }
    out.print(" in ");
    iterators.get(0).print(d, out);
    for(int i = 1; i < iterators.size(); i++) {
      out.print(", ");
      iterators.get(i).print(d, out);
    }
    out.print(" do");
    out.println();
    out.indent();
    Statement.printSequence(d, out, statements);
    out.dedent();
    out.print("end");
  }

}
