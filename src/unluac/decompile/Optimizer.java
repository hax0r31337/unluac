package unluac.decompile;

import java.util.List;

import unluac.decompile.block.Block;
import unluac.decompile.expression.Expression;
import unluac.decompile.statement.Assignment;
import unluac.decompile.statement.Statement;
import unluac.decompile.target.Target;
import unluac.decompile.target.VariableTarget;

/**
 * A post-decompilation peephole pass that mimics what a modern decompiler does
 * with throwaway temporaries: single-use copy propagation followed by
 * dead-assignment elimination.
 *
 * <p>The Lua compiler routinely loads a global/field into a register and then
 * consumes it once -- typically as the function being called or as a call
 * argument -- reusing the same register over and over. Because unluac classifies
 * registers over the whole function, every such load becomes its own named
 * assignment:
 *
 * <pre>
 *   L1 = ReadMem
 *   L2 = base
 *   L3 = i * 4
 *   L2 = L2 + L3
 *   L1 = L1(L2) &amp; 0xFFFFFFFF
 *   L4 = SaveU32ToPoint
 *   L5 = point
 *   L4(L5, value)
 * </pre>
 *
 * This pass folds each single-use load back into the statement that consumes it:
 *
 * <pre>
 *   L2 = base + i * 4
 *   L1 = ReadMem(L2) &amp; 0xFFFFFFFF
 *   SaveU32ToPoint(point, value)
 * </pre>
 *
 * <h2>When a fold is legal</h2>
 *
 * A definition {@code L = value} is folded into the next statement that reads
 * {@code L} when all of the following hold:
 * <ul>
 *   <li>{@code L} is read exactly once before it is next written (single use);</li>
 *   <li>{@code L} is dead afterwards -- the consumer overwrites it, or the first
 *       later statement to touch it is a clean overwrite;</li>
 *   <li>moving {@code value} to the read site reorders no side effect: either the
 *       read is at the head (first-evaluated leaf) of the very next statement, or
 *       {@code value} is pure and (a) every statement skipped over is a
 *       side-effect-free local assignment that does not clobber what {@code value}
 *       reads, and (b) nothing evaluated before the read in the consumer performs
 *       a call.</li>
 * </ul>
 *
 * Method-call receivers are never folded (they read the local twice -- as the
 * receiver and the implicit self argument -- so they fail the single-use test),
 * which keeps the {@code :} sugar intact. Results that are read more than once,
 * or whose value cannot be safely moved, are left as readable named locals.
 */
public class Optimizer {

  private Optimizer() {}

  /** Entry point; {@code body} is the function's outermost block. */
  public static void optimize(Block body) {
    optimize(body, true);
  }

  private static void optimize(Block block, boolean functionBody) {
    List<Statement> stmts = block.getStatements();
    if(stmts == null) return;
    // Post-order: optimize nested blocks first, then this list.
    for(Statement s : stmts) {
      if(s instanceof Block) {
        optimize((Block) s, false);
      }
    }
    eliminate(stmts, functionBody);
  }

  private static void eliminate(List<Statement> stmts, boolean functionBody) {
    // Iterate to a fixpoint. After a successful fold at i, resume at i - 1:
    // the usual enablement is the previous definition becoming foldable into
    // the statement the fold just rewrote. A fold can also unblock an earlier
    // definition much further back (by removing a later read its deadness scan
    // saw); the outer loop's final clean pass catches those.
    boolean changed = true;
    while(changed) {
      changed = false;
      int i = 0;
      while(i + 1 < stmts.size()) {
        if(tryFold(stmts, i, functionBody)) {
          changed = true;
          i = Math.max(0, i - 1);
        } else {
          i++;
        }
      }
    }
  }

  private static boolean tryFold(List<Statement> stmts, int i, boolean functionBody) {
    Statement defStmt = stmts.get(i);
    if(!(defStmt instanceof Assignment)) return false;
    Assignment def = (Assignment) defStmt;
    // A plain single-target local assignment that doesn't introduce the local
    // (declarations carry the `local` keyword) is the only candidate definition.
    if(def.getArity() != 1 || def.isDeclare()) return false;
    Target target = def.getFirstTarget();
    if(!(target instanceof VariableTarget)) return false;
    Declaration d = ((VariableTarget) target).decl;
    // For-loop bookkeeping variables are printed specially; never touch them.
    if(d.forLoop || d.forLoopExplicit) return false;
    // A variable captured as an upvalue is observed by reference: any call may
    // read it through a closure created *anywhere* in the function (even
    // before this definition), and a capturing closure may outlive the
    // function. Neither the single-use test nor the deadness scan below can
    // see those observers, so captured definitions are never folded.
    if(d.captured) return false;
    Expression value = def.getFirstValue();

    // Walk forward over inert intervening statements to the consumer of d.
    int j = i + 1;
    while(j < stmts.size() && isInert(stmts.get(j), value, d)) j++;
    if(j >= stmts.size()) return false;
    Statement use = stmts.get(j);

    // The consumer must read d exactly once.
    if(use.localReadCount(d) != 1) return false;

    boolean adjacentHead = (j == i + 1) && (use.getHeadLocal() == d);
    if(!adjacentHead) {
      // Crossing statements, or landing anywhere but the head, requires a pure
      // value and a side-effect-free prefix at the read site.
      if(!value.isPure()) return false;
      if(!use.pureLeftContext(d)) return false;
    }

    if(!killed(stmts, j, d, use, functionBody)) return false;

    use.replaceLocalUse(d, value);
    stmts.remove(i);
    return true;
  }

  /**
   * An intervening statement that the definition's value may be moved past: a
   * side-effect-free assignment to plain locals that neither references d nor
   * overwrites anything the value reads.
   */
  private static boolean isInert(Statement s, Expression value, Declaration d) {
    if(!(s instanceof Assignment)) return false;
    Assignment a = (Assignment) s;
    if(a.isDeclare()) return false;
    List<Declaration> targets = a.localTargets();
    if(targets == null) return false;            // a table/global/upvalue target carries an effect
    if(!a.valuesPure()) return false;            // a call in the value carries an effect
    if(a.localReadCount(d) != 0) return false;   // reads d -> value cannot move past it
    for(Declaration t : targets) {
      if(t == d) return false;                   // overwrites d -> there is no live use to fold
      if(value.localReadCount(t) != 0) return false; // clobbers something value reads
    }
    return true;
  }

  /**
   * Whether d carries no live value past the consumer, so its definition may be
   * dropped: the consumer overwrites d, or the first later statement to touch d
   * is a clean overwrite (with no read of d, and nothing opaque, in between),
   * or -- in the function's outermost statement list only -- no later statement
   * touches d at all, so the function exits with d dead. In a nested block,
   * running off the end of the list proves nothing: statements after the block
   * may still read d.
   */
  private static boolean killed(List<Statement> stmts, int useIndex, Declaration d, Statement use, boolean functionBody) {
    if(use.assignsTarget(d)) return true;
    // This scan is linear, but a `break` (possibly nested inside the consumer
    // or a later if-block) jumps out of the enclosing loop carrying d's old
    // value -- past a possible break, neither a clean overwrite nor
    // end-of-list proves d dead on every path.
    if(use.mayBreak()) return false;
    for(int k = useIndex + 1; k < stmts.size(); k++) {
      Statement s = stmts.get(k);
      if(isCleanOverwrite(s, d)) return true;
      // Any read of d (rc > 0), or an opaque statement such as a block (rc < 0),
      // reaching here means d's old value might still be observed -> not dead.
      if(s.localReadCount(d) != 0) return false;
      if(s.mayBreak()) return false;
    }
    return functionBody;
  }

  private static boolean isCleanOverwrite(Statement s, Declaration d) {
    if(!(s instanceof Assignment)) return false;
    Assignment a = (Assignment) s;
    if(a.isDeclare()) return false;
    return a.assignsTarget(d) && a.localReadCount(d) == 0;
  }

}
