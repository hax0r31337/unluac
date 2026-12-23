package unluac.decompile.statement;

import java.util.ArrayList;
import java.util.List;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.expression.Expression;
import unluac.decompile.target.Target;
import unluac.decompile.target.VariableTarget;

public class Assignment extends Statement {

  private final ArrayList<Target> targets = new ArrayList<Target>(5);
  private final ArrayList<Expression> values = new ArrayList<Expression>(5);

  private boolean allnil = true;
  private boolean declare = false;
  private int declareStart = 0;
  
  public Assignment() {
    
  }
  
  @Override
  public boolean beginsWithParen() {
    return targets.get(0).beginsWithParen();
  }
  
  @Override
  public boolean isMultiline() {
    for(Expression value : values) {
      if(value.isMultiline()) return true;
    }
    return false;
  }

  public List<Target> getTargets() {
    return targets;
  }

  public Target getFirstTarget() {
    return targets.get(0);
  }
  
  public Expression getFirstValue() {
    return values.get(0);
  }
  
  public boolean assignsTarget(Declaration decl) {
    for(Target target : targets) {
      if(target.isDeclaration(decl)) {
        return true;
      }
    }
    return false;
  }

  public boolean isDeclare() {
    return declare;
  }

  @Override
  public int localReadCount(Declaration decl) {
    int count = 0;
    for(Expression value : values) {
      count += value.localReadCount(decl);
    }
    for(Target target : targets) {
      count += target.localReadCount(decl);
    }
    return count;
  }

  @Override
  public Declaration getHeadLocal() {
    // Only a single plain local-target assignment exposes a head that can be
    // folded into; for those, nothing is evaluated before the value expression.
    if(targets.size() != 1 || !(targets.get(0) instanceof VariableTarget)) {
      return null;
    }
    return values.get(0).getHeadLocal();
  }

  @Override
  public boolean pureLeftContext(Declaration decl) {
    // Only model assignments whose targets are plain locals (no table/index
    // sub-expressions evaluated before the values).
    if(!allTargetsLocal()) return false;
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
    for(int i = 0; i < values.size(); i++) {
      values.set(i, values.get(i).replaceLocal(decl, replacement));
    }
  }

  /** All values are side-effect free. */
  public boolean valuesPure() {
    for(Expression value : values) {
      if(!value.isPure()) return false;
    }
    return true;
  }

  private boolean allTargetsLocal() {
    for(Target target : targets) {
      if(!(target instanceof VariableTarget)) return false;
    }
    return true;
  }

  /**
   * The declarations written by this assignment when every target is a plain
   * local variable; {@code null} if any target is a table/global/upvalue (which
   * would carry a side effect or sub-expression evaluation).
   */
  public List<Declaration> localTargets() {
    if(!allTargetsLocal()) return null;
    List<Declaration> result = new ArrayList<Declaration>(targets.size());
    for(Target target : targets) {
      result.add(((VariableTarget) target).decl);
    }
    return result;
  }
  
  public int getArity() {
    return targets.size();
  }
  
  public Assignment(Target target, Expression value) {
    targets.add(target);
    values.add(value);
    allnil = allnil && value.isNil();
  }

  public void addFirst(Target target, Expression value) {
    targets.add(0, target);
    values.add(0, value);
    allnil = allnil && value.isNil();
  }
  
  public void addLast(Target target, Expression value) {
    if(targets.contains(target)) {
      int index = targets.indexOf(target);
      targets.remove(index);
      value = values.remove(index);
    }
    targets.add(target);
    values.add(value);
    allnil = allnil && value.isNil();
  }
  
  public boolean assignListEquals(List<Declaration> decls) {
    if(decls.size() != targets.size()) return false;
    for(Target target : targets) {
      boolean found = false;
      for(Declaration decl : decls) {
        if(target.isDeclaration(decl)) {
          found = true;
          break;
        }
      }
      if(!found) return false;
    }
    return true;
  }
  
  public void declare(int declareStart) {
    declare = true;
    this.declareStart = declareStart;
  }
  
  private void printTarget(Decompiler d, Output out, Target target) {
    target.print(d, out);
    if(declare && target instanceof VariableTarget && ((VariableTarget) target).decl.toBeClosed) {
      out.print(" <close>");
    }
  }
  
  @Override
  public void print(Decompiler d, Output out) {
    if(!targets.isEmpty()) {
      if(declare) {
        out.print("local ");
      }
      boolean functionSugar = false;
      if(targets.size() == 1 && values.size() == 1 && values.get(0).isClosure() && targets.get(0).isFunctionName()) {
        Expression closure = values.get(0);
        //comment = "" + declareStart + " >= " + closure.closureUpvalueLine();
        //System.out.println("" + declareStart + " >= " + closure.closureUpvalueLine());
        // This check only works in Lua version 0x51
        if(!declare || declareStart >= closure.closureUpvalueLine()) {
          functionSugar = true;
        }
        if(targets.get(0).isLocal() && closure.isUpvalueOf(targets.get(0).getIndex())) {
          functionSugar = true;
        }
        //if(closure.isUpvalueOf(targets.get(0).))
      }
      if(!functionSugar) {
        printTarget(d, out, targets.get(0));
        for(int i = 1; i < targets.size(); i++) {
          out.print(", ");
          printTarget(d, out, targets.get(i));
        }
        if(!declare || !allnil) {
          out.print(" = ");
          Expression.printSequence(d, out, values, false, false);
        }
      } else {
        values.get(0).printClosure(d, out, targets.get(0));
      }
      if(comment != null) {
        out.print(" -- ");
        out.print(comment);
      }
    }
  }
  
}
