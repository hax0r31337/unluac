package unluac.decompile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import unluac.decompile.expression.Expression;
import unluac.decompile.expression.LocalVariable;
import unluac.decompile.target.Target;
import unluac.decompile.target.VariableTarget;

public class Registers {

  public final int registers;
  public final int length;

  private final Declaration[][] decls;
  private final Function f;
  private final Expression[][] values;
  private final int[][] updated;
  /**
   * Per (register, line) flag marking lines that lie inside a numeric/generic
   * for-loop's control region for that register (set-up loads through FORLOOP).
   * Used to keep the {@code forLoop} assignment-suppression scoped to the loop
   * itself, so a register reused as an ordinary local <em>after</em> the loop
   * is assignable again. See {@link #setInternalLoopVariable} and
   * {@link #isAssignable}.
   */
  private final boolean[][] loopActive;
  /**
   * Per (register, line) flag marking lines before a reused register's local
   * lifetime begins -- where it still holds a positional temporary (a table
   * constructor element, a call operand) that must inline rather than reference
   * the not-yet-live local declared in this register. See {@link #isLocal} and
   * {@link Declaration#declareLine}.
   */
  private final boolean[][] preLocal;

  public Registers(int registers, int length, Declaration[] declList, Function f) {
    this.registers = registers;
    this.length = length;
    decls = new Declaration[registers][length + 1];
    preLocal = new boolean[registers][length + 1];
    for(int i = 0; i < declList.length; i++) {
      Declaration decl = declList[i];
      int register;
      if(decl.registerFixed) {
        register = decl.register;
      } else {
        register = 0;
        while(decls[register][decl.begin] != null) {
          register++;
        }
        decl.register = register;
      }
      for(int line = decl.begin; line <= decl.end; line++) {
        decls[register][line] = decl;
      }
      // A declaration whose local lifetime starts after its begin line (a
      // register reused: a positional temporary -- table element, call operand --
      // before it becomes a named local) is masked over the temporary prefix so
      // those uses inline instead of referencing the not-yet-live local.
      for(int line = decl.begin; line < decl.declareLine; line++) {
        preLocal[register][line] = true;
      }
    }
    values = new Expression[registers][length + 1];
    for(int register = 0; register < registers; register++) {
      values[register][0] = Expression.NIL;
    }
    updated = new int[registers][length + 1];
    loopActive = new boolean[registers][length + 1];
    startedLines = new boolean[length + 1];
    Arrays.fill(startedLines, false);
    this.f = f;
  }

  public boolean isAssignable(int register, int line) {
    // A for-loop control register suppresses assignments only while the loop is
    // active. Outside that range the same register may be reused as an ordinary
    // local (common in stripped functions, where VariableFinder gives a single
    // whole-function declaration per register), and those assignments must be
    // emitted.
    return isLocal(register, line)
        && !(decls[register][line].forLoop && loopActive[register][line]);
  }
  
  public boolean isLocal(int register, int line) {
    if(register < 0) return false;
    return decls[register][line] != null && !preLocal[register][line];
  }
  
  public boolean isNewLocal(int register, int line) {
    Declaration decl = decls[register][line];
    return decl != null && decl.begin == line && !decl.forLoop;
  }
    
  public List<Declaration> getNewLocals(int line) {
    ArrayList<Declaration> locals = new ArrayList<Declaration>(registers);
    for(int register = 0; register < registers; register++) {
      if(isNewLocal(register, line)) {
        locals.add(getDeclaration(register, line));
      }
    }
    return locals;
  }
  
  public Declaration getDeclaration(int register, int line) {
    return decls[register][line];
  }
  
  private boolean[] startedLines;
  
  public void startLine(int line) {
    //if(startedLines[line]) return;
    startedLines[line] = true;
    for(int register = 0; register < registers; register++) {
      values[register][line] = values[register][line - 1];
      updated[register][line] = updated[register][line - 1];
    }
  }
  
  public Expression getExpression(int register, int line) {
    if(isLocal(register, line - 1)) {
      return new LocalVariable(getDeclaration(register, line - 1));
    } else {
      return values[register][line - 1];
    }
  }
  
  public Expression getKExpression(int register, int line) {
    if(f.isConstant(register)) {
      return f.getConstantExpression(f.constantIndex(register));
    } else {
      return getExpression(register, line);
    }
  }
  
  public Expression getValue(int register, int line) {
    return values[register][line - 1];
  }

  public int getUpdated(int register, int line) {
    return updated[register][line];
  }
  
  public void setValue(int register, int line, Expression expression) {
    values[register][line] = expression;
    updated[register][line] = line;
  }
  
  public Target getTarget(int register, int line) {
    if(!isLocal(register, line)) {
      throw new IllegalStateException("No declaration exists in register " + register + " at line " + line);
    }
    return new VariableTarget(decls[register][line]);
  }
  
  public void setInternalLoopVariable(int register, int begin, int end) {
    // The register genuinely holds a loop control value across the loop; never
    // treat it as a still-temporary pre-local here (clears any VariableFinder
    // declareLine mask that would otherwise hide it from getTarget/getValue).
    clearPreLocal(register, begin, end);
    Declaration decl = getDeclaration(register, begin);
    if(decl == null) {
      int last = (begin <= end) ? end - 1 : end;
      decl = new Declaration("_FOR_", begin, last);
      decl.register = register;
      newDeclaration(decl, register, begin, last);
      markLoopActive(register, begin, last);
    } else if(begin <= end && decl.begin < begin && decl.end >= end) {
      // A pre-existing declaration that starts before the loop and outlives it
      // is the stripped-function case: VariableFinder gave the register a single
      // whole-function declaration, but the loop reuses it as a hidden control
      // slot. Suppress assignments only up to the loop's end (covering the
      // init/limit/step set-up too), leaving the register assignable afterwards
      // where it is reused as an ordinary local.
      markLoopActive(register, 0, end - 1);
    } else {
      // A declaration already scoped to the loop (a freshly created one, or one
      // recovered from debug info): suppress its whole range, as before.
      markLoopActive(register, decl.begin, decl.end);
    }
    decl.forLoop = true;
  }

  public void setExplicitLoopVariable(int register, int begin, int end) {
    // The explicit loop variable is live across the loop; ensure it is not
    // masked as a pre-local temporary (TForBlock/ForBlock call getTarget on it).
    clearPreLocal(register, begin, end);
    Declaration decl = getDeclaration(register, begin);
    if(decl == null) {
      decl = new Declaration("_FORV_" + register + "_", begin, end);
      decl.register = register;
      newDeclaration(decl, register, begin, end);
    }
    // Note: forLoopExplicit (unlike forLoop) does not gate isAssignable, so an
    // explicit loop variable reused after the loop is already handled correctly;
    // no loopActive bookkeeping is required here.
    decl.forLoopExplicit = true;
  }

  private void markLoopActive(int register, int begin, int end) {
    int from = Math.max(0, begin);
    int to = Math.min(length, end);
    for(int line = from; line <= to; line++) {
      loopActive[register][line] = true;
    }
  }

  private void clearPreLocal(int register, int begin, int end) {
    int from = Math.max(0, Math.min(begin, end));
    int to = Math.min(length, Math.max(begin, end));
    for(int line = from; line <= to; line++) {
      preLocal[register][line] = false;
    }
  }

  private void newDeclaration(Declaration decl, int register, int begin, int end) {
    for(int line = begin; line <= end; line++) {
      decls[register][line] = decl;
    }
  }
  
}
