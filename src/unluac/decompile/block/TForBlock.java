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

  /** Register of the first declared loop variable. */
  private int explicitStart() {
    if(function.header.version == Version.LUA50) {
      return register + 2;
    }
    return register + function.header.version.getTForInternalRegisters();
  }

  @Override
  public void resolve() {
    // The iterator/state/control values (plus, in 5.4, the closing value); a
    // multi-value expression (a call or vararg) supplies every remaining slot,
    // so the list stops there.
    int slots = function.header.version == Version.LUA50 ? 3 : function.header.version.getTForInternalRegisters();
    for(int i = 0; i < slots; i++) {
      Expression value = r.getValue(register + i, begin - 1);
      iterators.add(value);
      if(value.isMultiple()) break;
    }
    // luac pads a short explist with nil, and the padding merges into the
    // same LOADNIL as an explicit trailing nil; `for k, v in next, t` is the
    // natural form of either.
    while(iterators.size() > 1 && iterators.get(iterators.size() - 1).isNil()) {
      iterators.remove(iterators.size() - 1);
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
  public boolean conditionReads(Declaration decl) {
    for(Expression iterator : iterators) {
      if(iterator.localReadCount(decl) > 0) return true;
    }
    return false;
  }

  @Override
  public List<Declaration> getLoopVariables() {
    List<Declaration> variables = new ArrayList<Declaration>(length);
    int first = explicitStart();
    for(int variable = first; variable < first + length; variable++) {
      variables.add(r.getDeclaration(variable, begin - 1));
    }
    return variables;
  }

  @Override
  public void print(Decompiler d, Output out) {
    out.print("for ");
    List<Declaration> variables = getLoopVariables();
    out.print(variables.get(0).name);
    for(int i = 1; i < variables.size(); i++) {
      out.print(", ");
      out.print(variables.get(i).name);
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
