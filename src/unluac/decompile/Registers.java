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
  /** For-loop variables declared here, rather than in the function's list. */
  private final List<Declaration> loopVariables = new ArrayList<Declaration>();

  public List<Declaration> getLoopVariables() {
    return loopVariables;
  }

  public Registers(int registers, int length, Declaration[] declList, Function f) {
    this.registers = registers;
    this.length = length;
    decls = new Declaration[registers][length + 1];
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
        if(decl.isActive(line) || line == decl.begin) decls[register][line] = decl;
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
    // A for-loop control register suppresses assignments only while the loop
    // (including its set-up loads) is active. Outside that range the same
    // register may be reused as an ordinary local (common in stripped
    // functions, where a captured register gets a single whole-function
    // declaration), and those assignments must be emitted.
    return isLocal(register, line) && !loopActive[register][line];
  }
  
  public boolean isLocal(int register, int line) {
    if(register < 0) return false;
    return decls[register][line] != null;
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
    // Inside a for-loop's set-up and body the register is loop state, even
    // when a longer-lived declaration (a stripped function's captured
    // register) nominally covers it: reads there are of the loaded value,
    // not of that variable.
    if(isLocal(register, line - 1) && !loopActive[register][line - 1]) {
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
  
  /**
   * Marks a hidden for-loop state register. For a numeric loop {@code begin}
   * is the FORPREP line and {@code end} the line after FORLOOP; for a generic
   * loop {@code begin} is the TFORCALL line and {@code end} the first body
   * line. {@code setupStart} is the first line of the loop's set-up loads
   * (init/limit/step or the iterator explist), whose writes to the register
   * belong to the {@code for} header rather than being assignments.
   */
  public void setInternalLoopVariable(int register, int begin, int end, int setupStart) {
    int loopEnd = (begin <= end) ? end - 1 : begin + 1;
    Declaration decl = getDeclaration(register, begin);
    if(decl == null && setupStart >= 0 && setupStart <= length) {
      // A stripped function's captured register may hold a declaration whose
      // chain ends at the loop's set-up (its last use feeds the loop header)
      // without covering the loop itself; it still owns the set-up lines.
      decl = getDeclaration(register, setupStart);
    }
    if(decl == null) {
      int last = (begin <= end) ? end - 1 : end;
      decl = new Declaration("_FOR_", begin, last);
      decl.register = register;
      newDeclaration(decl, register, begin, last);
      markLoopActive(register, begin, last);
      decl.forLoop = true;
    } else if(decl.begin < Math.min(begin, setupStart) || decl.end > loopEnd) {
      // A declaration that outlives the loop is the stripped-function case: a
      // captured register got a single whole-function declaration, and this
      // loop reuses it as a hidden control slot. Suppress only the loop's own
      // writes (from the set-up loads through the loop end); the variable's
      // assignments before and after the loop are real and must be emitted.
      markLoopActive(register, setupStart, loopEnd);
    } else {
      // A declaration already scoped to the loop (recovered from debug info):
      // suppress its whole range.
      markLoopActive(register, decl.begin, decl.end);
      decl.forLoop = true;
    }
  }

  public void setExplicitLoopVariable(int register, int begin, int end) {
    Declaration decl = getDeclaration(register, begin);
    if(decl == null || decl.begin < begin || decl.end > end) {
      // No declaration, or one that outlives the loop (a stripped function's
      // whole-register declaration for a captured register): the loop
      // variable is its own, loop-scoped variable, which shadows the outer
      // one for exactly the lines luac dedicates to it.
      decl = new Declaration("_FORV_" + register + "_", begin, end);
      decl.register = register;
      newDeclaration(decl, register, begin, end);
      loopVariables.add(decl);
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

  private void newDeclaration(Declaration decl, int register, int begin, int end) {
    for(int line = begin; line <= end; line++) {
      decls[register][line] = decl;
    }
  }
  
}
