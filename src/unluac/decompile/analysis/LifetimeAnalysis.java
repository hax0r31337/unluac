package unluac.decompile.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;

import unluac.Version;
import unluac.decompile.Code;
import unluac.decompile.Function;
import unluac.decompile.Op;
import unluac.parse.LFunction;
import unluac.parse.LUpvalue;

/**
 * Def-use chains with live-range splitting (PLAN.md Phase 3b).
 *
 * Per register, the whole-function lifetime is split into chains ("webs"): a
 * set of definitions and the uses they reach, merged across CFG joins. Each
 * chain is then classified:
 *
 * <ul>
 * <li>{@link Chain#TEMP}: an inlinable temporary -- exactly one use, def and
 * use in the same basic block, produced by the contiguous instruction run
 * feeding the use (luac scratch never survives a statement boundary). Handled
 * by the existing {@link unluac.decompile.Registers} inline machinery.</li>
 * <li>{@link Chain#LOCAL}: a named local with a tight [begin, end] scope
 * derived from the chain. A multi-use chain is never inlined -- that single
 * rule prevents one expression printing at two read sites.</li>
 * <li>{@link Chain#LOOP}: defined by for-loop bookkeeping opcodes; the block
 * machinery owns these registers, no declaration is emitted.</li>
 * <li>{@link Chain#PARAM}: parameter registers keep whole-function identity.</li>
 * </ul>
 *
 * The classification mirrors what luac's register allocator does in reverse:
 * at a statement boundary all scratch is dead and the live locals occupy a
 * dense register prefix, so a value read twice, read in another basic block,
 * or read across a statement gap must have been a named local in the source.
 */
public class LifetimeAnalysis {

  public static class Chain {
    public static final int PARAM = 0;
    public static final int LOCAL = 1;
    public static final int TEMP = 2;
    public static final int LOOP = 3;

    public int register;
    public int kind;
    public boolean captured;
    /** A read of this chain reached the function entry (anomalous bytecode);
     * the declaration is pinned to the function top. */
    public boolean entryFallback;
    /** Whether every use of this chain is a generic-for iterator consumption
     * (see {@link #USE_LOOPSETUP}); such a chain must stay inlinable. */
    public boolean loopSetup;
    /** First definition line; the declaration site for LOCAL chains. 0 means
     * "declare at function top" (non-dominating first def fallback). */
    public int begin;
    /** Last member line (def or use), inclusive. */
    public int end;
    /** The furthest line {@code end} may later be extended to (exclusive of
     * the register's next activity); used to snap local scopes to enclosing
     * block scope ends without colliding with the register's next chain. */
    public int activityLimit;
    public final List<Integer> defs = new ArrayList<Integer>();
    public final List<Integer> uses = new ArrayList<Integer>();

    @Override
    public String toString() {
      String k = kind == PARAM ? "param" : kind == LOCAL ? "local" : kind == TEMP ? "temp" : "loop";
      return k + " r" + register + " [" + begin + ".." + end + "] defs" + defs + " uses" + uses
          + (captured ? " captured" : "");
    }
  }

  // Def flags.
  private static final int DEF_ENTRY = 1;
  private static final int DEF_LOOP = 2;
  private static final int DEF_OPEN = 4;
  private static final int DEF_SET = 8;
  private static final int DEF_MULTI = 16;
  // Use flags.
  private static final int USE_CAPTURE = 1;
  private static final int USE_OPEN = 2;
  // A generic-for's iterator triple (function, state, control) is consumed
  // once at loop entry; the TForBlock machinery re-materializes it into the
  // `for ... in <iterator>` clause, so its producing chain must stay
  // inlinable (never a named local) even though a multi-result call produces
  // it -- otherwise a dead `do local f,s,c = pairs(t) end` block leaks out.
  private static final int USE_LOOPSETUP = 4;

  private final LFunction function;
  private final Code code;
  private final ControlFlowGraph cfg;
  private final Function f;
  private final int length;
  private final int registers;
  private final int paramCount;
  private final Op tforTarget;
  private final boolean oldLoadNil;

  // Per line: registers defined/used and parallel flags.
  private final int[][] defRegs;
  private final int[][] defFlags;
  private final int[][] useRegs;
  private final int[][] useFlags;

  // Per register: def sites. Index 0 is the synthetic entry definition.
  private final int[][] defLines;
  private final int[][] defSiteFlags;

  // Union-find over def sites, per register.
  private final int[][] webParent;

  // Resolved web root for each (line, register) use.
  private final int[][] webAtUse;

  private final boolean[] capturedRegister;

  public static List<Chain> analyze(LFunction function, Code code, ControlFlowGraph cfg) {
    return new LifetimeAnalysis(function, code, cfg).run();
  }

  private LifetimeAnalysis(LFunction function, Code code, ControlFlowGraph cfg) {
    this.function = function;
    this.code = code;
    this.cfg = cfg;
    this.f = new Function(function);
    this.length = code.length();
    this.registers = function.maximumStackSize;
    Version version = function.header.version;
    this.paramCount = function.numParams
        + ((version.usesImplicitArgRegister() && (function.vararg & 1) != 0) ? 1 : 0);
    this.tforTarget = version.getTForTarget();
    this.oldLoadNil = version.usesOldLoadNilEncoding();
    this.defRegs = new int[length + 1][];
    this.defFlags = new int[length + 1][];
    this.useRegs = new int[length + 1][];
    this.useFlags = new int[length + 1][];
    this.defLines = new int[registers][];
    this.defSiteFlags = new int[registers][];
    this.webParent = new int[registers][];
    this.webAtUse = new int[length + 1][];
    this.capturedRegister = new boolean[registers];
  }

  private List<Chain> run() {
    collectEffects();
    indexDefSites();
    resolveUses();
    markGapCrossings();
    return buildChains();
  }

  // ==== Effect collection ====

  private static class EffectList {
    int[] regs = new int[4];
    int[] flags = new int[4];
    int count = 0;

    void add(int register, int flag) {
      if(count == regs.length) {
        int[] r = new int[count * 2];
        int[] g = new int[count * 2];
        System.arraycopy(regs, 0, r, 0, count);
        System.arraycopy(flags, 0, g, 0, count);
        regs = r;
        flags = g;
      }
      regs[count] = register;
      flags[count] = flag;
      count++;
    }

    int[] regsArray() {
      int[] result = new int[count];
      System.arraycopy(regs, 0, result, 0, count);
      return result;
    }

    int[] flagsArray() {
      int[] result = new int[count];
      System.arraycopy(flags, 0, result, 0, count);
      return result;
    }
  }

  private EffectList defs;
  private EffectList uses;

  private void def(int register, int flag) {
    if(register >= 0 && register < registers) defs.add(register, flag);
  }

  private void use(int register, int flag) {
    if(register >= 0 && register < registers) uses.add(register, flag);
  }

  private void useK(int operand, int flag) {
    if(!f.isConstant(operand)) use(operand, flag);
  }

  private void capture(int register) {
    use(register, USE_CAPTURE);
    if(register >= 0 && register < registers) {
      capturedRegister[register] = true;
    }
  }

  private void collectEffects() {
    for(int line = 1; line <= length; line++) {
      defs = new EffectList();
      uses = new EffectList();
      if(!cfg.isPhantom(line)) {
        collectLine(line);
      }
      defRegs[line] = defs.regsArray();
      defFlags[line] = defs.flagsArray();
      useRegs[line] = uses.regsArray();
      useFlags[line] = uses.flagsArray();
    }
    defs = null;
    uses = null;
  }

  private void collectLine(int line) {
    int A = code.A(line);
    int B = code.B(line);
    int C = code.C(line);
    switch(code.op(line)) {
      case MOVE:
        def(A, 0);
        use(B, 0);
        break;
      case LOADK:
      case LOADKX:
      case GETUPVAL:
      case GETGLOBAL:
      case NEWTABLE:
      case NEWTABLE50:
        def(A, 0);
        break;
      case LOADBOOL:
        def(A, isCompareSetLoadBool(line) ? DEF_SET : 0);
        break;
      case LOADNIL: {
        int max = oldLoadNil ? B : A + B;
        for(int register = A; register <= max; register++) {
          def(register, 0);
        }
        break;
      }
      case GETTABUP:
        def(A, 0);
        useK(C, 0);
        break;
      case GETTABLE:
        def(A, 0);
        use(B, 0);
        useK(C, 0);
        break;
      case SETUPVAL:
      case SETGLOBAL:
        use(A, 0);
        break;
      case SETTABUP:
        useK(B, 0);
        useK(C, 0);
        break;
      case SETTABLE:
        use(A, 0);
        useK(B, 0);
        useK(C, 0);
        break;
      case SELF:
        def(A, 0);
        def(A + 1, 0);
        use(B, 0);
        useK(C, 0);
        break;
      case ADD:
      case SUB:
      case MUL:
      case DIV:
      case MOD:
      case POW:
      case IDIV:
      case BAND:
      case BOR:
      case BXOR:
      case SHL:
      case SHR:
        def(A, 0);
        useK(B, 0);
        useK(C, 0);
        break;
      case UNM:
      case NOT:
      case LEN:
      case BNOT:
        def(A, 0);
        use(B, 0);
        break;
      case CONCAT:
        def(A, 0);
        for(int register = B; register <= C; register++) {
          use(register, 0);
        }
        break;
      case JMP: {
        // A generic-for's iterator triple is consumed at loop entry: model the
        // reads at the entry JMP (mirroring setInternalLoopVariable), so the
        // triple's loads stay inlinable into the for statement. The in-loop
        // rereads by TFORLOOP/TFORCALL are loop bookkeeping, not chain uses.
        int target = line + 1 + code.sBx(line);
        if(target >= 1 && target <= length && code.op(target) == tforTarget && code.sBx(line) >= 0) {
          int tA = code.A(target);
          use(tA, USE_LOOPSETUP);
          use(tA + 1, USE_LOOPSETUP);
          use(tA + 2, USE_LOOPSETUP);
        }
        break;
      }
      case EQ:
      case LT:
      case LE:
        useK(B, 0);
        useK(C, 0);
        break;
      case TEST:
        use(A, 0);
        break;
      case TESTSET:
        def(A, DEF_SET);
        use(B, 0);
        break;
      case TEST50:
        use(B, 0);
        if(A != B) def(A, DEF_SET);
        break;
      case CALL: {
        use(A, 0);
        if(B == 0) {
          for(int register = A + 1; register < registers; register++) {
            use(register, USE_OPEN);
          }
        } else {
          for(int register = A + 1; register <= A + B - 1; register++) {
            use(register, 0);
          }
        }
        if(C == 0) {
          for(int register = A; register < registers; register++) {
            def(register, DEF_OPEN);
          }
        } else if(C == 2) {
          def(A, 0);
        } else if(C > 2) {
          for(int register = A; register <= A + C - 2; register++) {
            def(register, DEF_MULTI);
          }
        }
        break;
      }
      case TAILCALL: {
        use(A, 0);
        if(B == 0) {
          for(int register = A + 1; register < registers; register++) {
            use(register, USE_OPEN);
          }
        } else {
          for(int register = A + 1; register <= A + B - 1; register++) {
            use(register, 0);
          }
        }
        break;
      }
      case RETURN: {
        if(B == 0) {
          for(int register = A; register < registers; register++) {
            use(register, USE_OPEN);
          }
        } else {
          for(int register = A; register <= A + B - 2; register++) {
            use(register, 0);
          }
        }
        break;
      }
      case FORPREP:
        // The loop consumes init/limit/step here; the control register writes
        // (here and at FORLOOP) are loop bookkeeping.
        use(A, 0);
        use(A + 1, 0);
        use(A + 2, 0);
        def(A, DEF_LOOP);
        break;
      case FORLOOP:
        def(A, DEF_LOOP);
        def(A + 3, DEF_LOOP);
        break;
      case TFORPREP:
        // Lua 5.0: jumps to its TFORLOOP; the loop state is consumed there.
        use(A, USE_LOOPSETUP);
        use(A + 1, USE_LOOPSETUP);
        use(A + 2, USE_LOOPSETUP);
        break;
      case TFORCALL:
        for(int index = 1; index <= C; index++) {
          def(A + 2 + index, DEF_LOOP);
        }
        break;
      case TFORLOOP:
        if(tforTarget == Op.TFORCALL) {
          def(A, DEF_LOOP); // 5.2/5.3 back-jump form
        } else {
          for(int index = 1; index <= C; index++) {
            def(A + 2 + index, DEF_LOOP);
          }
        }
        break;
      case SETLIST: {
        use(A, 0);
        if(B == 0) {
          for(int register = A + 1; register < registers; register++) {
            use(register, USE_OPEN);
          }
        } else {
          for(int register = A + 1; register <= A + B; register++) {
            use(register, 0);
          }
        }
        break;
      }
      case SETLIST50:
      case SETLISTO: {
        use(A, 0);
        int n = code.Bx(line) % 32;
        int last = code.op(line) == Op.SETLISTO ? registers - 1 : A + n + 1;
        for(int register = A + 1; register <= last; register++) {
          use(register, code.op(line) == Op.SETLISTO ? USE_OPEN : 0);
        }
        break;
      }
      case VARARG: {
        if(B == 0) {
          for(int register = A; register < registers; register++) {
            def(register, DEF_OPEN);
          }
        } else if(B == 2) {
          def(A, 0);
        } else {
          for(int register = A; register <= A + B - 2; register++) {
            def(register, DEF_MULTI);
          }
        }
        break;
      }
      case CLOSURE: {
        def(A, 0);
        LFunction child = function.functions[code.Bx(line)];
        if(function.header.version.usesInlineUpvalueDeclarations()) {
          // 5.0/5.1 encode the bindings as MOVE/GETUPVAL pseudo-instructions
          // after the CLOSURE (phantom lines); decode them directly rather
          // than relying on LUpvalue.instack, which is only populated once a
          // Decompiler has run.
          for(int i = 0; i < child.numUpvalues && line + 1 + i <= length; i++) {
            int uline = line + 1 + i;
            if(code.op(uline) == Op.MOVE) {
              capture(code.B(uline));
            }
          }
        } else {
          for(LUpvalue upvalue : child.upvalues) {
            if(upvalue.instack) {
              capture(upvalue.idx);
            }
          }
        }
        break;
      }
      case CLOSE:
      case EXTRAARG:
        break;
      default:
        break;
    }
  }

  /** A LOADBOOL that is part of a compare-set pair (the boolean materialization
   * of a comparison): either it skips (C != 0) or its neighbor does. */
  private boolean isCompareSetLoadBool(int line) {
    if(code.C(line) != 0) return true;
    if(line > 1 && code.op(line - 1) == Op.LOADBOOL && code.C(line - 1) != 0) return true;
    if(line < length && code.op(line + 1) == Op.LOADBOOL && code.C(line + 1) != 0) return true;
    return false;
  }

  // ==== Def sites and reaching definitions ====

  private void indexDefSites() {
    int[] counts = new int[registers];
    for(int register = 0; register < registers; register++) {
      counts[register] = 1; // synthetic entry definition
    }
    for(int line = 1; line <= length; line++) {
      for(int register : defRegs[line]) {
        counts[register]++;
      }
    }
    for(int register = 0; register < registers; register++) {
      defLines[register] = new int[counts[register]];
      defSiteFlags[register] = new int[counts[register]];
      defLines[register][0] = 0;
      defSiteFlags[register][0] = DEF_ENTRY;
      webParent[register] = new int[counts[register]];
      for(int i = 0; i < counts[register]; i++) {
        webParent[register][i] = i;
      }
      counts[register] = 1;
    }
    for(int line = 1; line <= length; line++) {
      for(int i = 0; i < defRegs[line].length; i++) {
        int register = defRegs[line][i];
        defLines[register][counts[register]] = line;
        defSiteFlags[register][counts[register]] = defFlags[line][i];
        counts[register]++;
      }
    }
  }

  private int defSiteAt(int register, int line) {
    int[] lines = defLines[register];
    for(int i = 1; i < lines.length; i++) {
      if(lines[i] == line) return i;
    }
    return -1;
  }

  private int find(int register, int site) {
    int[] parent = webParent[register];
    int root = site;
    while(parent[root] != root) {
      root = parent[root];
    }
    while(parent[site] != root) {
      int next = parent[site];
      parent[site] = root;
      site = next;
    }
    return root;
  }

  private void union(int register, int a, int b) {
    int ra = find(register, a);
    int rb = find(register, b);
    if(ra != rb) webParent[register][Math.max(ra, rb)] = Math.min(ra, rb);
  }

  /**
   * Forward may-analysis of reaching definitions, one register at a time, then
   * resolution of every use to its reaching def set. A use reached by several
   * defs joins them into one web.
   */
  private void resolveUses() {
    int blockCount = cfg.blocks.size();
    for(int line = 1; line <= length; line++) {
      webAtUse[line] = new int[useRegs[line].length];
    }
    for(int register = 0; register < registers; register++) {
      int siteCount = defLines[register].length;
      BitSet[] in = new BitSet[blockCount];
      BitSet[] out = new BitSet[blockCount];
      for(int i = 0; i < blockCount; i++) {
        in[i] = new BitSet(siteCount);
        out[i] = new BitSet(siteCount);
      }
      in[0].set(0); // entry definition reaches the entry block
      boolean changed = true;
      while(changed) {
        changed = false;
        for(BasicBlock block : cfg.blocks) {
          BitSet newIn = new BitSet(siteCount);
          if(block.index == 0) newIn.set(0);
          for(BasicBlock pred : block.predecessors) {
            newIn.or(out[pred.index]);
          }
          in[block.index] = newIn;
          BitSet newOut = (BitSet) newIn.clone();
          int lastDef = -1;
          for(int line = block.begin; line <= block.end; line++) {
            int site = hasDef(register, line) ? defSiteAt(register, line) : -1;
            if(site >= 0) lastDef = site;
          }
          if(lastDef >= 0) {
            newOut.clear();
            newOut.set(lastDef);
          }
          if(!newOut.equals(out[block.index])) {
            out[block.index] = newOut;
            changed = true;
          }
        }
      }
      // Walk each block, resolving uses against the running def set.
      for(BasicBlock block : cfg.blocks) {
        BitSet current = (BitSet) in[block.index].clone();
        for(int line = block.begin; line <= block.end; line++) {
          int[] regs = useRegs[line];
          for(int i = 0; i < regs.length; i++) {
            if(regs[i] != register) continue;
            int first = current.nextSetBit(0);
            if(first < 0) {
              // Use with no reaching definition: treat as reaching entry.
              current.set(0);
              first = 0;
            }
            for(int site = current.nextSetBit(first + 1); site >= 0; site = current.nextSetBit(site + 1)) {
              union(register, first, site);
            }
            webAtUse[line][i] = find(register, first);
          }
          int site = hasDef(register, line) ? defSiteAt(register, line) : -1;
          if(site >= 0) {
            current.clear();
            current.set(site);
          }
        }
      }
    }
  }

  private boolean hasDef(int register, int line) {
    for(int r : defRegs[line]) {
      if(r == register) return true;
    }
    return false;
  }

  // ==== Statement-boundary detection (contiguity walk) ====

  private boolean[][] gapCrossing; // [register][web root]

  /**
   * For every consuming line, walk backwards through its basic block
   * collecting the registers its operands transitively come from. luac
   * evaluates an expression as one contiguous instruction run, so an operand
   * whose definition lies before the first non-contributing instruction
   * survived a statement boundary -- its web must be a named local, or
   * inlining it would move its computation across other statements.
   */
  private void markGapCrossings() {
    gapCrossing = new boolean[registers][];
    for(int register = 0; register < registers; register++) {
      gapCrossing[register] = new boolean[defLines[register].length];
    }
    boolean[] pending = new boolean[registers];
    for(int line = 1; line <= length; line++) {
      if(cfg.isPhantom(line) || useRegs[line].length == 0) continue;
      BasicBlock block = cfg.blockAt(line);
      int pendingCount = 0;
      for(int register : useRegs[line]) {
        if(!pending[register]) {
          pending[register] = true;
          pendingCount++;
        }
      }
      int pline = line - 1;
      while(pendingCount > 0 && pline >= block.begin) {
        if(!cfg.isPhantom(pline)) {
          boolean contributes = false;
          for(int register : defRegs[pline]) {
            if(pending[register]) contributes = true;
          }
          if(!contributes) break;
          for(int register : defRegs[pline]) {
            if(pending[register]) {
              pending[register] = false;
              pendingCount--;
            }
          }
          for(int register : useRegs[pline]) {
            if(!pending[register]) {
              pending[register] = true;
              pendingCount++;
            }
          }
        }
        pline--;
      }
      // Unresolved operands crossed a statement gap (or the block boundary).
      if(pendingCount > 0) {
        for(int register = 0; register < registers; register++) {
          if(pending[register]) {
            markPendingLocal(register, pline, line);
          }
        }
      }
      java.util.Arrays.fill(pending, false);
    }
  }

  /**
   * The walk left {@code register} unresolved: the def reaching whichever use
   * pulled it into the ancestor set crosses a gap. Conservatively mark the
   * webs reaching this register at every use line in (pline, line].
   */
  private void markPendingLocal(int register, int pline, int line) {
    for(int l = Math.max(1, pline + 1); l <= line; l++) {
      int[] regs = useRegs[l];
      for(int i = 0; i < regs.length; i++) {
        if(regs[i] == register) {
          gapCrossing[register][find(register, webAtUse[l][i])] = true;
        }
      }
    }
  }

  // ==== Chain construction and classification ====

  private List<Chain> buildChains() {
    List<Chain> chains = new ArrayList<Chain>();
    for(int register = 0; register < registers; register++) {
      // Parameters and captured registers keep a single whole-register chain.
      if(register < paramCount || capturedRegister[register]) {
        for(int site = 1; site < defLines[register].length; site++) {
          union(register, 0, site);
        }
      }
      int siteCount = defLines[register].length;
      Chain[] byRoot = new Chain[siteCount];
      boolean[] nonLoopSetupUse = new boolean[siteCount];
      boolean[] anyLoopSetupUse = new boolean[siteCount];
      for(int site = 0; site < siteCount; site++) {
        int root = find(register, site);
        Chain chain = byRoot[root];
        if(chain == null) {
          chain = new Chain();
          chain.register = register;
          byRoot[root] = chain;
        }
        if((defSiteFlags[register][site] & DEF_ENTRY) == 0) {
          chain.defs.add(defLines[register][site]);
        }
      }
      for(int line = 1; line <= length; line++) {
        int[] regs = useRegs[line];
        for(int i = 0; i < regs.length; i++) {
          if(regs[i] == register) {
            int root = find(register, webAtUse[line][i]);
            byRoot[root].uses.add(line);
            if((useFlags[line][i] & USE_LOOPSETUP) != 0) {
              anyLoopSetupUse[root] = true;
            } else {
              nonLoopSetupUse[root] = true;
            }
          }
        }
      }
      for(int root = 0; root < siteCount; root++) {
        Chain chain = byRoot[root];
        if(chain == null) continue;
        if(chain.defs.isEmpty() && chain.uses.isEmpty()) continue; // bare entry web
        chain.loopSetup = anyLoopSetupUse[root] && !nonLoopSetupUse[root];
        classify(chain, register, root);
        chains.add(chain);
      }
    }
    mergeOverlappingLocals(chains);
    computeRanges(chains);
    return chains;
  }

  private void classify(Chain chain, int register, int root) {
    chain.captured = capturedRegister[register];
    if(register < paramCount) {
      chain.kind = Chain.PARAM;
      return;
    }
    int flags = 0;
    for(int line : chain.defs) {
      int site = defSiteAt(register, line);
      flags |= defSiteFlags[register][site];
    }
    boolean isEntryWeb = rootHasEntry(register, root);
    if((flags & DEF_LOOP) != 0) {
      chain.kind = Chain.LOOP;
      return;
    }
    if(chain.loopSetup && !chain.captured) {
      // The whole chain feeds only a generic-for iterator triple, consumed
      // once at loop entry; keep it inlinable so the TForBlock materializes
      // it into the `for ... in <iterator>` clause rather than a dead
      // `do local f,s,c = pairs(t) end` block leaking above the loop.
      chain.kind = Chain.TEMP;
      return;
    }
    if(chain.captured) {
      chain.kind = Chain.LOCAL;
      return;
    }
    if((flags & DEF_OPEN) != 0) {
      // Part of an open (variable-count) call/vararg run: positionally
      // consumed, never a named local.
      chain.kind = Chain.TEMP;
      return;
    }
    if(isEntryWeb) {
      // A read reached the function entry for a non-parameter register --
      // anomalous bytecode; declare from the top to stay safe.
      chain.kind = Chain.LOCAL;
      chain.begin = 0;
      chain.entryFallback = true;
      return;
    }
    int reads = chain.uses.size();
    if((flags & DEF_SET) != 0) {
      // A TESTSET/compare-set group writes its target from several branch
      // arms that merge at the consumer; branch structure machinery (SetBlock
      // and friends) reassembles it as one expression, so multi-def and
      // cross-block do not disqualify inlining here.
      chain.kind = (reads == 1) ? Chain.TEMP : Chain.LOCAL;
      return;
    }
    if(reads != 1 || chain.defs.size() != 1 || (flags & DEF_MULTI) != 0) {
      chain.kind = Chain.LOCAL;
      return;
    }
    if(gapCrossing[register][root]) {
      chain.kind = Chain.LOCAL;
      return;
    }
    int defLine = chain.defs.get(0);
    int useLine = chain.uses.get(0);
    if(useLine <= defLine || cfg.blockAt(defLine) != cfg.blockAt(useLine)) {
      chain.kind = Chain.LOCAL;
      return;
    }
    chain.kind = Chain.TEMP;
  }

  private boolean rootHasEntry(int register, int root) {
    return find(register, 0) == root && register >= paramCount;
  }

  /**
   * Two LOCAL chains of one register with overlapping line ranges are the
   * same source variable partially split by disjoint paths (an assignment on
   * one branch, the original value observed on another); merge them so only
   * one declaration claims the register slot over any line.
   */
  private void mergeOverlappingLocals(List<Chain> chains) {
    boolean changed = true;
    while(changed) {
      changed = false;
      for(int i = 0; i < chains.size() && !changed; i++) {
        Chain a = chains.get(i);
        if(a.kind != Chain.LOCAL) continue;
        for(int j = i + 1; j < chains.size() && !changed; j++) {
          Chain b = chains.get(j);
          if(b.kind != Chain.LOCAL || a.register != b.register) continue;
          if(first(a) <= last(b) && first(b) <= last(a)) {
            a.defs.addAll(b.defs);
            a.uses.addAll(b.uses);
            a.entryFallback |= b.entryFallback;
            chains.remove(j);
            changed = true;
          }
        }
      }
    }
  }

  private static int first(Chain chain) {
    int min = Integer.MAX_VALUE;
    for(int line : chain.defs) min = Math.min(min, line);
    for(int line : chain.uses) min = Math.min(min, line);
    return min;
  }

  private static int last(Chain chain) {
    int max = 0;
    for(int line : chain.defs) max = Math.max(max, line);
    for(int line : chain.uses) max = Math.max(max, line);
    return max;
  }

  private void computeRanges(List<Chain> chains) {
    // All activity per register, for activityLimit computation.
    List<List<Chain>> byRegister = new ArrayList<List<Chain>>();
    for(int register = 0; register < registers; register++) {
      byRegister.add(new ArrayList<Chain>());
    }
    for(Chain chain : chains) {
      byRegister.get(chain.register).add(chain);
    }
    int outerScopeEnd = length + function.header.version.getOuterBlockScopeAdjustment();
    for(Chain chain : chains) {
      if(chain.kind != Chain.LOCAL) continue;
      if(chain.entryFallback && !chain.defs.isEmpty()) {
        // begin already forced to 0
      } else if(chain.defs.isEmpty()) {
        chain.begin = first(chain);
        if(chain.begin == Integer.MAX_VALUE) chain.begin = 0;
      } else {
        // Declare at the first definition. A captured chain unions every def
        // site (the closure aliases the register), which used to read as an
        // entry web and pin the declaration to the function top; the
        // dominance check below is what actually guarantees the declaration
        // is in scope everywhere. Two cases must keep the top declaration:
        // a use preceding every def, and a closure capturing the register it
        // is itself assigned to (`local function f`) -- declaring at the
        // CLOSURE line would make the self-reference fall out of scope.
        int firstDef = Integer.MAX_VALUE;
        for(int line : chain.defs) firstDef = Math.min(firstDef, line);
        if(first(chain) < firstDef || capturesOwnDef(chain)) {
          chain.begin = 0;
        } else {
          chain.begin = firstDef;
        }
      }
      chain.end = Math.min(Math.max(last(chain), chain.begin), outerScopeEnd);
      // The first def must dominate every other member for the declaration to
      // be in scope at each of them; otherwise declare at function top.
      if(chain.begin > 0 && !firstDefDominates(chain)) {
        chain.begin = 0;
      }
      if(chain.begin == 0) {
        chain.end = outerScopeEnd;
        chain.activityLimit = outerScopeEnd;
        continue;
      }
      int next = Integer.MAX_VALUE;
      for(Chain other : byRegister.get(chain.register)) {
        if(other == chain) continue;
        int firstOther = first(other);
        if(firstOther > chain.end) next = Math.min(next, firstOther);
      }
      chain.activityLimit = next == Integer.MAX_VALUE ? outerScopeEnd : Math.min(next - 1, outerScopeEnd);
    }
  }

  /** Whether some def line of the chain is a CLOSURE capturing the chain's
   * own register (`local function f` self-reference). */
  private boolean capturesOwnDef(Chain chain) {
    for(int line : chain.defs) {
      int[] regs = useRegs[line];
      for(int i = 0; i < regs.length; i++) {
        if(regs[i] == chain.register && (useFlags[line][i] & USE_CAPTURE) != 0) {
          return true;
        }
      }
    }
    return false;
  }

  private boolean firstDefDominates(Chain chain) {
    int begin = chain.begin;
    BasicBlock beginBlock = cfg.blockAt(begin);
    for(int line : chain.defs) {
      if(!dominatesLine(beginBlock, begin, line)) return false;
    }
    for(int line : chain.uses) {
      if(!dominatesLine(beginBlock, begin, line)) return false;
    }
    return true;
  }

  private boolean dominatesLine(BasicBlock beginBlock, int begin, int line) {
    if(line == begin) return true;
    BasicBlock block = cfg.blockAt(line);
    if(block == beginBlock) return line >= begin;
    return cfg.dominates(beginBlock, block);
  }

}
