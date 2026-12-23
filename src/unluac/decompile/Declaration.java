package unluac.decompile;

import unluac.parse.LLocal;

public class Declaration {

  /** Provisional in a stripped function until {@link Namer} has run. */
  public String name;
  public final int begin;
  /**
   * Last line of this declaration's scope. Ordinarily fixed at construction,
   * but chain-derived stripped-mode locals (PLAN.md Phase 3) have their tight
   * def-use end snapped out to an enclosing block scope once blocks are known
   * (see {@link Decompiler}); hence non-final.
   */
  public int end;
  public int register;

  /**
   * Whether {@link #register} was assigned by analysis and must be honored,
   * rather than recomputed by {@link Registers}' first-free-slot scan. Set for
   * chain-derived declarations, whose tight scopes would otherwise land in the
   * wrong slot.
   */
  public boolean registerFixed = false;

  /**
   * The furthest line {@link #end} may be extended to without colliding with
   * the register's next chain (see LifetimeAnalysis); -1 when not applicable.
   * Used to snap chain-derived scopes to enclosing block scope ends.
   */
  public int activityLimit = -1;

  /**
   * The lines where the register really holds this variable, if it had to be
   * declared up front although the register has other uses before or after.
   */
  public int activeBegin = 0;
  public int activeEnd = Integer.MAX_VALUE;

  /** Whether the register holds this variable at the line. */
  public boolean isActive(int line) {
    return line >= begin && line <= end && line >= activeBegin && line <= activeEnd;
  }
  
  /**
   * Whether some closure in this function captures this variable as an
   * upvalue. A captured variable is observed by reference: any function call
   * may read or write it through the closure, and the closure may outlive the
   * function entirely. The Optimizer must never fold or delete its
   * definitions. Set by {@link Decompiler} once register assignments are
   * known.
   */
  public boolean captured = false;

  /**
   * Lua 5.4 {@code <close>} attribute, recovered from the TBC instruction
   * that follows the variable's initialization.
   */
  public boolean toBeClosed = false;

  /**
   * Whether this is an invisible for-loop book-keeping variable.
   */
  public boolean forLoop = false;
  
  /**
   * Whether this is an explicit for-loop declared variable.
   */
  public boolean forLoopExplicit = false;
  
  public Declaration(LLocal local) {
    this.name = local.toString();
    this.begin = local.start;
    this.end = local.end;
  }

  public Declaration(String name, int begin, int end) {
    this.name = name;
    this.begin = begin;
    this.end = end;
  }
  
}
