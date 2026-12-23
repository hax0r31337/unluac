package unluac.decompile.statement;

import java.util.ArrayList;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.expression.Expression;

public class Return extends Statement {

  private Expression[] values;
  
  public Return() {
    values = new Expression[0];
  }
  
  public Return(Expression value) {
    values = new Expression[1];
    values[0] = value;
  }
  
  public Return(Expression[] values) {
    this.values = values;
  }
  
  @Override
  public void print(Decompiler d, Output out) {
    out.print("do ");
    printTail(d, out);
    out.print(" end");
  }
  
  @Override
  public void printTail(Decompiler d, Output out) {
    out.print("return");
    if(values.length > 0) {
      out.print(" ");
      ArrayList<Expression> rtns = new ArrayList<Expression>(values.length);
      for(Expression value : values) {
        rtns.add(value);
      }
      Expression.printSequence(d, out, rtns, false, true);
    }
  }

  @Override
  public boolean isMultiline() {
    for(Expression value : values) {
      if(value.isMultiline()) return true;
    }
    return false;
  }

  @Override
  public int localReadCount(Declaration decl) {
    int count = 0;
    for(Expression value : values) {
      count += value.localReadCount(decl);
    }
    return count;
  }

  @Override
  public Declaration getHeadLocal() {
    return values.length > 0 ? values[0].getHeadLocal() : null;
  }

  @Override
  public boolean pureLeftContext(Declaration decl) {
    for(Expression value : values) {
      if(value.localReadCount(decl) > 0) {
        return value.pureLeftContext(decl);
      }
      if(!value.isPure()) return false;
    }
    return true;
  }

  @Override
  public void replaceLocalUse(Declaration decl, Expression replacement) {
    for(int i = 0; i < values.length; i++) {
      values[i] = values[i].replaceLocal(decl, replacement);
    }
  }

}
