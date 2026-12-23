package unluac.decompile.statement;

import java.util.List;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.block.IfThenElseBlock;
import unluac.decompile.expression.Expression;
import unluac.decompile.target.Target;
import unluac.decompile.target.VariableTarget;

abstract public class Statement {

  /**
   * Prints out a sequences of statements on separate lines. Correctly
   * informs the last statement that it is last in a block. Statements that
   * span several lines are set off by blank lines.
   */
  public static void printSequence(Decompiler d, Output out, List<Statement> stmts) {
    int n = stmts.size();
    for(int i = 0; i < n; i++) {
      boolean last = (i + 1 == n);
      Statement stmt = stmts.get(i);
      if(i > 0 && isSeparated(stmts.get(i - 1), stmt)) {
        out.blankLine();
      }
      if(stmt.beginsWithParen() && (i > 0 || d.getVersion().isAllowedPreceedingSemicolon())) {
        out.print(";");
      }
      if(last) {
        stmt.printTail(d, out);
      } else {
        stmt.print(d, out);
      }
      if(!(stmt instanceof IfThenElseBlock)) {
        out.println();
      }
    }
  }
    
  /** Whether a blank line belongs between two consecutive statements. */
  private static boolean isSeparated(Statement previous, Statement next) {
    if(previous instanceof IfThenElseBlock) return false; // its else follows
    if(previous.isMultiline()) return true;
    if(!next.isMultiline()) return false;
    // Keep `local x = f()` together with the `if x then` that tests it.
    if(previous instanceof Assignment) {
      for(Target target : ((Assignment) previous).getTargets()) {
        if(target instanceof VariableTarget && next.conditionReads(((VariableTarget) target).decl)) {
          return false;
        }
      }
    }
    return true;
  }

  /** Whether the statement prints on more than one line. */
  public boolean isMultiline() {
    return false;
  }

  /**
   * Whether the header of this control structure (an if or while condition,
   * the bounds or iterator of a for loop) reads {@code decl}.
   */
  public boolean conditionReads(Declaration decl) {
    return false;
  }

  abstract public void print(Decompiler d, Output out);

  public void printTail(Decompiler d, Output out) {
    print(d, out);
  }
  
  public String comment;
  
  public void addComment(String comment) {
    this.comment = comment;
  }
  
  public boolean beginsWithParen() {
    return false;
  }

  // ==== Aggressive assignment-elimination support ====
  // See unluac.decompile.Optimizer. A statement reports how many times a local
  // is read, which local (if any) is its first-evaluated leaf, and can fold a
  // propagated value into that head position. The default behaviour is "this
  // statement is opaque": an unknown read count (-1) keeps the Optimizer from
  // touching anything it does not understand.

  public int localReadCount(Declaration decl) {
    return -1;
  }

  /**
   * How many times a statement list reads the value {@code decl} holds on
   * entry, or -1 if any statement scanned is opaque. Counting stops after a
   * statement that assigns {@code decl} as a whole-variable target: every
   * later statement in the list is dominated by that overwrite and reads the
   * new value, not the incoming one. (This holds inside loop bodies too --
   * each iteration executes the same prefix before the overwrite.) Used by
   * container blocks to expose their body to the Optimizer.
   */
  public static int sequenceIncomingReadCount(List<Statement> stmts, Declaration decl) {
    int count = 0;
    for(Statement stmt : stmts) {
      int c = stmt.localReadCount(decl);
      if(c < 0) return -1;
      count += c;
      if(stmt.assignsTarget(decl)) break;
    }
    return count;
  }

  /**
   * Whether executing this statement can transfer control out of the enclosing
   * loop (a {@code break}, possibly nested in a non-loop block). The
   * Optimizer's deadness scan walks a statement list linearly; past a
   * statement that may break, a later overwrite proves nothing, because the
   * break path leaves the list carrying the old value. (A {@code return} needs
   * no such flag: it exits the function, where every local is dead, and any
   * value it reads is visible through {@link #localReadCount}.)
   */
  public boolean mayBreak() {
    return false;
  }

  /** Whether any statement in the list {@link #mayBreak}. */
  public static boolean sequenceMayBreak(List<Statement> stmts) {
    for(Statement stmt : stmts) {
      if(stmt.mayBreak()) return true;
    }
    return false;
  }

  public Declaration getHeadLocal() {
    return null;
  }

  /**
   * Given that {@code decl} is read exactly once in this statement, whether
   * everything evaluated before that read is side-effect free (see
   * {@link Expression#pureLeftContext}). Returns false for statements the
   * Optimizer does not model.
   */
  public boolean pureLeftContext(Declaration decl) {
    return false;
  }

  /**
   * Replaces the (single) read of {@code decl} in this statement with
   * {@code replacement}.
   */
  public void replaceLocalUse(Declaration decl, Expression replacement) {
    // no-op by default
  }

  /**
   * Whether this statement assigns to the given declaration as one of its
   * targets.
   */
  public boolean assignsTarget(Declaration decl) {
    return false;
  }

}
