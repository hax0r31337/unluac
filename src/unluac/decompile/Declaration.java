package unluac.decompile;

import unluac.parse.LLocal;

public class Declaration {

  public final String name;
  public final int begin;
  public final int end;
  public int register;

  /**
   * The line at which this declaration's local lifetime actually begins. Equal
   * to {@link #begin} for an ordinary local, but greater when the register is
   * reused: it holds a positional temporary (a table constructor element, a call
   * operand) over {@code [begin, declareLine)} before becoming this named local.
   * {@link Registers} masks that prefix so the temporary uses inline. Set by
   * {@link VariableFinder}; defaults to {@code begin}.
   */
  public int declareLine;
  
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
    this.declareLine = local.start;
  }

  public Declaration(String name, int begin, int end) {
    this.name = name;
    this.begin = begin;
    this.end = end;
    this.declareLine = begin;
  }
  
}
