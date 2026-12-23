package unluac.decompile;

import java.util.ArrayList;
import java.util.List;

import unluac.decompile.block.AlwaysLoop;
import unluac.decompile.block.Block;
import unluac.decompile.block.Break;
import unluac.decompile.block.DoEndBlock;
import unluac.decompile.block.ElseEndBlock;
import unluac.decompile.block.Goto;
import unluac.decompile.block.IfThenElseBlock;
import unluac.decompile.block.IfThenEndBlock;
import unluac.decompile.block.RepeatBlock;
import unluac.decompile.block.WhileBlock;
import unluac.decompile.expression.Expression;
import unluac.decompile.statement.Assignment;
import unluac.decompile.statement.Declare;
import unluac.decompile.statement.IfStatement;
import unluac.decompile.statement.Return;
import unluac.decompile.statement.Statement;

/**
 * Reorders control flow for reading, after the {@link Optimizer} has run:
 *
 * <ul>
 * <li>an {@code else} after a branch that returns or breaks is flattened, and
 * a short exiting branch is moved to the front as a guard;</li>
 * <li>a long branch that exits, followed by a short exit, is inverted into a
 * guard ({@code if not c then return x end ...});</li>
 * <li>a long {@code if} that ends a function becomes an early return;</li>
 * <li>{@code if not c then A else B end} becomes
 * {@code if c then B else A end}, and empty branches are dropped;</li>
 * <li>{@code while true do if c then break end ...} becomes
 * {@code while not c do ...}.</li>
 * </ul>
 *
 * Every rewrite evaluates the same conditions and statements in the same
 * order. Splicing a branch into the enclosing list widens the scope of the
 * locals it declares, so that is done only if nothing after it could resolve
 * a name to them. Bodies are processed innermost first, and no rewrite
 * produces input for its own inverse, so the pass reaches a fixpoint.
 */
public class Restructurer {

  /** Largest body (see {@link #weight}) that reads as a guard. */
  private static final int GUARD_WEIGHT = 2;
  /** Largest arm of an if-elseif chain that is kept together as a dispatch. */
  private static final int DISPATCH_ARM_WEIGHT = 3;
  /** Smallest body worth un-nesting by inverting its condition. */
  private static final int BODY_WEIGHT = 3;
  /** The same, where the guard needs a {@code return} the source didn't have. */
  private static final int TAIL_BODY_WEIGHT = 4;

  private Restructurer() {}

  /** {@code body} is the function's outermost block. */
  public static void restructure(Block body, boolean mainChunk) {
    List<Statement> stmts = body.getStatements();
    lower(stmts);
    // The compiler ends every function with an extra bare return, which is not
    // printed; keep it out of the way so real tail positions are visible.
    int last = stmts.size() - 1;
    if(last < 0 || !(stmts.get(last) instanceof Return)) {
      throw new IllegalStateException("function does not end in a return");
    }
    Statement implicitReturn = stmts.remove(last);
    restructure(stmts, false, !mainChunk);
    stmts.add(implicitReturn);
  }

  // ==== Lowering to IfStatement ====

  private static void lower(List<Statement> stmts) {
    for(int i = 0; i < stmts.size(); i++) {
      Statement stmt = stmts.get(i);
      if(!(stmt instanceof Block)) continue;
      List<Statement> body = ((Block) stmt).getStatements();
      if(body == null) continue;
      lower(body);
      if(stmt instanceof IfThenEndBlock) {
        stmts.set(i, makeIf(((IfThenEndBlock) stmt).getCondition(), body, null));
      } else if(stmt instanceof IfThenElseBlock) {
        IfThenElseBlock ifThen = (IfThenElseBlock) stmt;
        List<Statement> elseBody = null;
        if(i + 1 < stmts.size() && stmts.get(i + 1) instanceof ElseEndBlock) {
          elseBody = ((ElseEndBlock) stmts.remove(i + 1)).getStatements();
          lower(elseBody);
        }
        stmts.set(i, makeIf(ifThen.getCondition(), body, elseBody));
      }
    }
  }

  private static IfStatement makeIf(Expression condition, List<Statement> thenBody, List<Statement> elseBody) {
    if(elseBody != null && elseBody.isEmpty()) elseBody = null;
    if(thenBody.isEmpty() && elseBody != null) {
      return new IfStatement(condition.negate(), elseBody, null);
    }
    return new IfStatement(condition, thenBody, elseBody);
  }

  // ==== Rewriting ====

  /**
   * @param repeatBody the list is the body of a repeat loop, whose until
   *        condition can still see the locals declared in it
   * @param functionTail falling off the end of the list returns
   */
  private static void restructure(List<Statement> stmts, boolean repeatBody, boolean functionTail) {
    for(int i = 0; i < stmts.size(); i++) {
      Statement stmt = stmts.get(i);
      if(stmt instanceof IfStatement) {
        restructureArms((IfStatement) stmt);
      } else if(stmt instanceof Block && ((Block) stmt).getStatements() != null) {
        restructure(((Block) stmt).getStatements(), stmt instanceof RepeatBlock, false);
        if(stmt instanceof AlwaysLoop) {
          stmts.set(i, foldLoopCondition((AlwaysLoop) stmt));
        }
      }
    }
    for(int i = 0; i < stmts.size(); i++) {
      while(stmts.get(i) instanceof IfStatement && rewrite(stmts, i, repeatBody, functionTail)) {
        // retry until no rule applies
      }
    }
  }

  private static void restructureArms(IfStatement stmt) {
    // An elseif is not a list of its own: rewriting it as one could splice
    // statements in next to it and turn it back into a nested if.
    while(true) {
      restructure(stmt.thenBody, false, false);
      IfStatement next = stmt.getElseIf();
      if(next == null) break;
      stmt = next;
    }
    if(stmt.elseBody != null) {
      restructure(stmt.elseBody, false, false);
    }
  }

  private static Block foldLoopCondition(AlwaysLoop loop) {
    List<Statement> body = loop.getStatements();
    if(!body.isEmpty() && body.get(0) instanceof IfStatement) {
      IfStatement first = (IfStatement) body.get(0);
      if(first.elseBody == null && first.thenBody.size() == 1 && first.thenBody.get(0) instanceof Break) {
        return new WhileBlock(loop, first.condition.negate(), body.subList(1, body.size()));
      }
    }
    return loop;
  }

  private static boolean rewrite(List<Statement> stmts, int i, boolean repeatBody, boolean functionTail) {
    IfStatement stmt = (IfStatement) stmts.get(i);
    boolean last = i + 1 == stmts.size();
    if(stmt.elseBody == null) {
      return last
        ? functionTail && returnEarly(stmts, i, stmt)
        : !repeatBody && hoistTrailingExit(stmts, i, stmt);
    }
    boolean elseIf = stmt.getElseIf() != null;
    boolean thenExits = exits(stmt.thenBody);
    boolean elseExits = exits(stmt.elseBody);
    int thenWeight = weight(stmt.thenBody);
    int elseWeight = weight(stmt.elseBody);
    if(thenExits && isDispatch(stmt)) return false;
    if(thenExits && (!elseExits || elseIf || thenWeight <= elseWeight)
        && canSplice(stmt.elseBody, last, repeatBody)) {
      stmts.addAll(i + 1, stmt.elseBody);
      stmt.elseBody = null;
      return true;
    }
    if(elseExits && !elseIf && (elseWeight <= GUARD_WEIGHT || elseWeight <= thenWeight)
        && canSplice(stmt.thenBody, last, repeatBody)) {
      stmts.addAll(i + 1, stmt.thenBody);
      stmt.condition = stmt.condition.negate();
      stmt.thenBody = stmt.elseBody;
      stmt.elseBody = null;
      return true;
    }
    if(!elseIf && stmt.condition.isNegation()) {
      List<Statement> thenBody = stmt.thenBody;
      stmt.condition = stmt.condition.negate();
      stmt.thenBody = stmt.elseBody;
      stmt.elseBody = thenBody;
      return true;
    }
    return false;
  }

  /** {@code if c then BODY end <end of function>} */
  private static boolean returnEarly(List<Statement> stmts, int i, IfStatement stmt) {
    if(weight(stmt.thenBody) < TAIL_BODY_WEIGHT) return false;
    List<Statement> guard = new ArrayList<Statement>();
    guard.add(new Return());
    invertInto(stmts, stmt, guard);
    return true;
  }

  /** {@code if c then BODY; return x end return y} */
  private static boolean hoistTrailingExit(List<Statement> stmts, int i, IfStatement stmt) {
    List<Statement> tail = stmts.subList(i + 1, stmts.size());
    if(!exits(stmt.thenBody) || !exits(tail)) return false;
    if(weight(tail) > GUARD_WEIGHT || weight(stmt.thenBody) < BODY_WEIGHT) return false;
    // One of several parallel cases: inverting only the last would hide that.
    if(i > 0 && stmts.get(i - 1) instanceof IfStatement) {
      IfStatement previous = (IfStatement) stmts.get(i - 1);
      if(exits(previous.thenBody) && weight(previous.thenBody) >= BODY_WEIGHT) return false;
    }
    List<Statement> guard = new ArrayList<Statement>(tail);
    tail.clear();
    invertInto(stmts, stmt, guard);
    return true;
  }

  /** {@code stmt} is last in {@code stmts}; its body moves out behind it. */
  private static void invertInto(List<Statement> stmts, IfStatement stmt, List<Statement> guard) {
    stmts.addAll(stmt.thenBody);
    stmt.condition = stmt.condition.negate();
    stmt.thenBody = guard;
  }

  // ==== Queries ====

  private static boolean canSplice(List<Statement> body, boolean last, boolean repeatBody) {
    if(last && !repeatBody) return true;
    for(Statement stmt : body) {
      if(stmt instanceof Declare) return false;
      if(stmt instanceof Assignment && ((Assignment) stmt).isDeclare()) return false;
    }
    // Nothing may follow a return or break within a list.
    return last || !exits(body);
  }

  /** Whether control never runs off the end of the list. */
  private static boolean exits(List<Statement> stmts) {
    if(stmts.isEmpty()) return false;
    Statement stmt = stmts.get(stmts.size() - 1);
    if(stmt instanceof Return || stmt instanceof Break || stmt instanceof Goto) return true;
    if(stmt instanceof DoEndBlock) return exits(((DoEndBlock) stmt).getStatements());
    if(stmt instanceof IfStatement) {
      IfStatement s = (IfStatement) stmt;
      return s.elseBody != null && exits(s.thenBody) && exits(s.elseBody);
    }
    return false;
  }

  /**
   * An if-elseif chain of short exiting arms, like a switch that returns a
   * value per case; its parallel shape reads better than separate guards.
   */
  private static boolean isDispatch(IfStatement stmt) {
    if(stmt.getElseIf() == null) return false;
    while(true) {
      if(!exits(stmt.thenBody) || weight(stmt.thenBody) > DISPATCH_ARM_WEIGHT) return false;
      IfStatement next = stmt.getElseIf();
      if(next == null) break;
      stmt = next;
    }
    return stmt.elseBody == null || weight(stmt.elseBody) <= DISPATCH_ARM_WEIGHT;
  }

  /** Number of statements, including nested ones but not nested functions. */
  private static int weight(List<Statement> stmts) {
    int weight = 0;
    for(Statement stmt : stmts) {
      weight++;
      if(stmt instanceof IfStatement) {
        IfStatement s = (IfStatement) stmt;
        weight += weight(s.thenBody);
        if(s.elseBody != null) weight += weight(s.elseBody);
      } else if(stmt instanceof Block && ((Block) stmt).getStatements() != null) {
        weight += weight(((Block) stmt).getStatements());
      }
    }
    return weight;
  }

}
