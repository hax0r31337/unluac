package unluac.decompile.statement;

import java.util.List;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Output;
import unluac.decompile.block.IfThenElseBlock;
import unluac.decompile.expression.Expression;

abstract public class Statement {

  /**
   * Prints out a sequences of statements on separate lines. Correctly
   * informs the last statement that it is last in a block.
   */
  public static void printSequence(Decompiler d, Output out, List<Statement> stmts) {
    int n = stmts.size();
    for(int i = 0; i < n; i++) {
      boolean last = (i + 1 == n);
      Statement stmt = stmts.get(i);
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
