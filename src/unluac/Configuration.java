package unluac;

public class Configuration {

  public boolean rawstring = false;

  /**
   * When set, single-use temporary registers in stripped functions are
   * materialized as named local variables (a "dead" variable assignment)
   * instead of being inlined into the expression that consumes them.
   *
   * This trades compactness for readability: deeply nested compound
   * expressions are broken up into a sequence of simple, named steps.
   */
  public boolean deadVariables = false;

  /**
   * When set (the default), a post-decompilation peephole pass folds throwaway
   * temporaries back into the statement that consumes them, the way a modern
   * decompiler does. This removes the noise of a register being loaded with a
   * global/field only to be immediately called or indexed, e.g. turning
   *
   *   L = SaveU32ToPoint
   *   L(point, value)
   *
   * into {@code SaveU32ToPoint(point, value)}. The transform is conservative and
   * behaviour-preserving (see {@link unluac.decompile.Optimizer}); disable it
   * with {@code --no-eliminate} to get the verbatim register-by-register output.
   */
  public boolean eliminateAssignments = true;

}
