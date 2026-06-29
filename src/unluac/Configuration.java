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

}
