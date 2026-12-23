package unluac.decompile.expression;

import unluac.decompile.Decompiler;
import unluac.decompile.Output;

public class TableReference extends Expression {

  private final Expression table;
  private final Expression index;
  
  public TableReference(Expression table, Expression index) {
    super(PRECEDENCE_ATOMIC);
    this.table = table;
    this.index = index;
  }

  @Override
  public boolean isMultiline() {
    return table.isMultiline() || index.isMultiline();
  }

  @Override
  public int getConstantIndex() {
    return Math.max(table.getConstantIndex(), index.getConstantIndex());
  }

  @Override
  public int localReadCount(unluac.decompile.Declaration decl) {
    return table.localReadCount(decl) + index.localReadCount(decl);
  }

  @Override
  public unluac.decompile.Declaration getHeadLocal() {
    return table.getHeadLocal();
  }

  @Override
  public boolean isPure() {
    return table.isPure() && index.isPure();
  }

  @Override
  public boolean pureLeftContext(unluac.decompile.Declaration decl) {
    if(table.localReadCount(decl) > 0) {
      return table.pureLeftContext(decl);
    }
    return table.isPure() && index.pureLeftContext(decl);
  }

  @Override
  public Expression replaceLocal(unluac.decompile.Declaration decl, Expression replacement) {
    Expression newTable = table.replaceLocal(decl, replacement);
    Expression newIndex = index.replaceLocal(decl, replacement);
    if(newTable == table && newIndex == index) return this;
    return new TableReference(newTable, newIndex);
  }
  
  @Override
  public void print(Decompiler d, Output out) {
    boolean isGlobal = table.isEnvironmentTable(d) && index.isIdentifier();
    if(!isGlobal) {
      if(table.isUngrouped()) {
        out.print("(");
        table.print(d, out);
        out.print(")");
      }
      else
      {
        table.print(d, out);
      }
    }
    if(index.isIdentifier()) {
      if(!isGlobal) {
        out.print(".");
      }
      out.print(index.asName());
    } else {
      out.print("[");
      index.printBraced(d, out);
      out.print("]");
    }
  }

  @Override
  public boolean isDotChain() {
    return index.isIdentifier() && table.isDotChain();
  }
  
  @Override
  public boolean isMemberAccess() {
    return index.isIdentifier();
  }
  
  @Override
  public boolean beginsWithParen() {
    return table.isUngrouped() || table.beginsWithParen();
  }
  
  @Override
  public Expression getTable() {
    return table;
  }
  
  @Override
  public String getField() {
    return index.asName();
  }

  
}
