package unluac.decompile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import unluac.decompile.analysis.ControlFlowGraph;
import unluac.decompile.analysis.LifetimeAnalysis;
import unluac.decompile.analysis.LifetimeAnalysis.Chain;
import unluac.parse.LFunction;

/**
 * Recovers local-variable declarations for a stripped function, where no
 * debug info survives. Declarations are derived from def-use chains with
 * live-range splitting ({@link LifetimeAnalysis} over a {@link ControlFlowGraph}):
 *
 * <ul>
 * <li>parameters (and the Lua 5.0/5.1 implicit {@code arg} slot) keep a
 * whole-function declaration;</li>
 * <li>each {@link Chain#LOCAL} chain becomes one declaration at its first
 * definition line with a tight {@code [begin, end]} scope (later snapped out
 * to an enclosing block scope by {@link Decompiler} to avoid spurious
 * {@code do..end} wrappers);</li>
 * <li>{@link Chain#TEMP} and {@link Chain#LOOP} chains emit nothing -- the
 * {@link Registers} inline machinery and the for-loop block machinery own
 * them respectively.</li>
 * </ul>
 *
 * A multi-use chain is never inlined, which is what keeps a single expression
 * from being printed at two read sites.
 */
public class VariableFinder {

  public static Declaration[] process(Decompiler d, int args, int registers) {
    Code code = d.code;
    LFunction function = d.function;
    ControlFlowGraph cfg = new ControlFlowGraph(function, code);
    List<Chain> chains = LifetimeAnalysis.analyze(function, code, cfg);
    if(Boolean.getBoolean("unluac.debug.chains")) {
      for(Chain chain : chains) {
        System.err.println("-- chain " + chain);
      }
    }
    int scopeEnd = code.length() + d.getVersion().getOuterBlockScopeAdjustment();
    int argRegister = (d.getVersion().usesImplicitArgRegister() && (function.vararg & 1) != 0) ? 1 : 0;
    int paramCount = args + argRegister;
    // Names use a counter local to this function, not a shared static one:
    // the text must be identical every time this same function is decompiled
    // (the round-trip fixpoint check compares decompile output byte-for-byte),
    // and Lua scoping is per-function so cross-function uniqueness is moot.
    int seq = 0;
    List<Declaration> declList = new ArrayList<Declaration>();
    for(int register = 0; register < paramCount && register < registers; register++) {
      String id = register < args ? "A" : "L";
      Declaration decl = new Declaration(id + register + "_" + seq++, 0, scopeEnd);
      decl.register = register;
      decl.registerFixed = true;
      declList.add(decl);
    }
    List<Chain> locals = new ArrayList<Chain>();
    for(Chain chain : chains) {
      if(chain.kind == Chain.LOCAL && chain.register >= paramCount) {
        locals.add(chain);
      }
    }
    // Declared in scope-entry order so Registers' slot bookkeeping and the
    // decl-header emission see them the way the source did.
    Collections.sort(locals, new Comparator<Chain>() {
      @Override
      public int compare(Chain a, Chain b) {
        if(a.begin != b.begin) return a.begin - b.begin;
        return a.register - b.register;
      }
    });
    for(Chain chain : locals) {
      Declaration decl = new Declaration("L" + chain.register + "_" + seq++, chain.begin,
          chain.begin == 0 ? scopeEnd : chain.end);
      decl.register = chain.register;
      decl.registerFixed = true;
      decl.activityLimit = chain.begin == 0 ? -1 : chain.activityLimit;
      if(chain.begin == 0) {
        decl.activeBegin = chain.activeBegin;
        decl.activeEnd = chain.activeEnd;
      }
      declList.add(decl);
    }
    return declList.toArray(new Declaration[declList.size()]);
  }

  private VariableFinder() {}

}
