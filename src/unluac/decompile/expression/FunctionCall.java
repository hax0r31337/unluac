package unluac.decompile.expression;

import java.util.ArrayList;

import unluac.decompile.Decompiler;
import unluac.decompile.Output;

public class FunctionCall extends Expression {

  private final Expression function;
  private final Expression[] arguments;
  private final boolean multiple;
  
  public FunctionCall(Expression function, Expression[] arguments, boolean multiple) {
    super(PRECEDENCE_ATOMIC);
    this.function = function;
    this.arguments = arguments;
    this.multiple = multiple;
  }

  @Override
  public boolean isMultiline() {
    if(function.isMultiline()) return true;
    for(Expression argument : arguments) {
      if(argument.isMultiline()) return true;
    }
    return false;
  }

  @Override
  public int getConstantIndex() {
    int index = function.getConstantIndex();
    for(Expression argument : arguments) {
      index = Math.max(argument.getConstantIndex(), index);
    }
    return index;
  }

  @Override
  public int localReadCount(unluac.decompile.Declaration decl) {
    int count = function.localReadCount(decl);
    for(Expression argument : arguments) {
      count += argument.localReadCount(decl);
    }
    return count;
  }

  @Override
  public unluac.decompile.Declaration getHeadLocal() {
    // For a method call the receiver object is shared by reference between the
    // function and the first argument; folding a value into it would break the
    // ':' sugar. Method receivers are virtually never single-use loads anyway.
    if(isMethodCall()) return null;
    return function.getHeadLocal();
  }

  @Override
  public boolean isPure() {
    return false;
  }

  @Override
  public boolean pureLeftContext(unluac.decompile.Declaration decl) {
    // The call itself is sequenced after its sub-expressions, so a read inside
    // the function or an argument only has to clear the call-free parts that
    // precede it in evaluation order.
    if(function.localReadCount(decl) > 0) {
      return function.pureLeftContext(decl);
    }
    if(!function.isPure()) return false;
    for(int i = 0; i < arguments.length; i++) {
      if(arguments[i].localReadCount(decl) > 0) {
        return arguments[i].pureLeftContext(decl);
      }
      if(!arguments[i].isPure()) return false;
    }
    return true;
  }

  @Override
  public Expression replaceLocal(unluac.decompile.Declaration decl, Expression replacement) {
    Expression newFunction = function.replaceLocal(decl, replacement);
    Expression[] newArgs = null;
    for(int i = 0; i < arguments.length; i++) {
      Expression r = arguments[i].replaceLocal(decl, replacement);
      if(r != arguments[i]) {
        if(newArgs == null) newArgs = arguments.clone();
        newArgs[i] = r;
      }
    }
    if(newFunction == function && newArgs == null) return this;
    return new FunctionCall(newFunction, newArgs == null ? arguments : newArgs, multiple);
  }
  
  @Override
  public boolean isMultiple() {
    return multiple;
  }
  
  @Override
  public void printMultiple(Decompiler d, Output out) {
    if(!multiple) {
      out.print("(");
    }
    print(d, out);
    if(!multiple) {
      out.print(")");
    }
  }
  
  private boolean isMethodCall() {
    return function.isMemberAccess() && arguments.length > 0 && function.getTable() == arguments[0];
  }
  
  @Override
  public boolean beginsWithParen() {
    if(isMethodCall()) {
      Expression obj = function.getTable();
      return obj.isUngrouped() || obj.beginsWithParen();
    } else {
      return function.isUngrouped() || function.beginsWithParen();
    }
  }
  
  @Override
  public void print(Decompiler d, Output out) {
    ArrayList<Expression> args = new ArrayList<Expression>(arguments.length);
    if(isMethodCall()) {
      Expression obj = function.getTable();
      if(obj.isUngrouped()) {
        out.print("(");
        obj.print(d, out);
        out.print(")");
      } else {
        obj.print(d, out);
      }
      out.print(":");
      out.print(function.getField());
      for(int i = 1; i < arguments.length; i++) {
        args.add(arguments[i]);
      }
    } else {
      if(function.isUngrouped()) {
        out.print("(");
        function.print(d, out);
        out.print(")");
      } else {
        function.print(d, out);
      }
      for(int i = 0; i < arguments.length; i++) {
        args.add(arguments[i]);
      }
    }
    out.print("(");
    Expression.printSequence(d, out, args, false, true);
    out.print(")");
  }
  
}
