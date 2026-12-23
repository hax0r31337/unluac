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
    /** If {@code begin} is 0: the lines where the register holds the variable. */
    public int activeBegin;
    public int activeEnd;
    public final List<Integer> defs = new ArrayList<Integer>();
    public final List<Integer> uses = new ArrayList<Integer>();
    /** Use flags parallel to {@link #uses}. */
    final List<Integer> useFlagList = new ArrayList<Integer>();
    /** For a chain defined by a NEWTABLE: the last line of the constructor's
     * own entry stores (the definition line when there are none). The local
     * only comes into scope after it, as with debug info. */
    public int constructorEnd = -1;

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
  // The table operand of a store (SETTABLE/SETI/SETFIELD/SETLIST). When the
  // table is a fresh NEWTABLE, such stores are the constructor's own entries
  // rather than reads of a variable: the constructor must stay inlinable so
  // `{x = 1}` is not split into `local t = {}; t.x = 1`.
  private static final int USE_STORE = 8;

  private final LFunction function;
  private final Code code;
  private final ControlFlowGraph cfg;
  private final Function f;
  private final int length;
  private final int registers;
  private final int paramCount;
  private final Op tforTarget;
  private final boolean oldLoadNil;
  /** Lua 5.4 operand encoding (k flag, immediates, dedicated K opcodes). */
  private final boolean kflag;
  private final int tforInternal;
  /** Lua 5.2/5.3: upvalues are closed by a JMP whose A is the level + 1. */
  private final boolean closeJump;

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

  // Chain of each (register, web root), for lookups during range computation.
  private Chain[][] chainOf;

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
    this.kflag = version.usesConstantFlag();
    this.tforInternal = function.header.dialect.tforInternal;
    this.closeJump = version.usesCloseJump();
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
    findValueRegions();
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

  /** An RK(C) operand: a register unless flagged as a constant. */
  private void useRK(int line, int operand, int flag) {
    if(kflag) {
      if(code.k(line) == 0) use(operand, flag);
    } else {
      useK(operand, flag);
    }
  }

  /** An operand that is RK before 5.4 and a plain register in 5.4. */
  private void useR(int operand, int flag) {
    if(kflag) {
      use(operand, flag);
    } else {
      useK(operand, flag);
    }
  }

  /** An operand that is RK before 5.4 and a constant index in 5.4. */
  private void useKOnly(int operand, int flag) {
    if(!kflag) {
      useK(operand, flag);
    }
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
      case LOADI:
      case LOADF:
      case GETUPVAL:
      case GETGLOBAL:
      case NEWTABLE:
      case NEWTABLE50:
        def(A, 0);
        break;
      case LOADBOOL:
      case LOADFALSE:
      case LFALSESKIP:
      case LOADTRUE:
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
        useKOnly(C, 0);
        break;
      case GETTABLE:
        def(A, 0);
        use(B, 0);
        useR(C, 0);
        break;
      case GETI:
      case GETFIELD:
        def(A, 0);
        use(B, 0);
        break;
      case SETUPVAL:
      case SETGLOBAL:
        use(A, 0);
        break;
      case SETTABUP:
        useKOnly(B, 0);
        useRK(line, C, 0);
        break;
      case SETTABLE:
        use(A, USE_STORE);
        useR(B, 0);
        useRK(line, C, 0);
        break;
      case SETI:
      case SETFIELD:
        use(A, USE_STORE);
        useRK(line, C, 0);
        break;
      case SELF:
        def(A, 0);
        def(A + 1, 0);
        use(B, 0);
        useRK(line, C, 0);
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
        useR(B, 0);
        useR(C, 0);
        break;
      case ADDI:
      case ADDK:
      case SUBK:
      case MULK:
      case MODK:
      case POWK:
      case DIVK:
      case IDIVK:
      case BANDK:
      case BORK:
      case BXORK:
      case SHRI:
      case SHLI:
        def(A, 0);
        use(B, 0);
        break;
      case UNM:
      case NOT:
      case LEN:
      case BNOT:
        def(A, 0);
        use(B, 0);
        break;
      case CONCAT: {
        def(A, 0);
        int first = kflag ? A : B;
        int last = kflag ? A + B - 1 : C;
        for(int register = first; register <= last; register++) {
          use(register, 0);
        }
        break;
      }
      case JMP: {
        // A generic-for's iterator triple is consumed at loop entry: model the
        // reads at the entry JMP (mirroring setInternalLoopVariable), so the
        // triple's loads stay inlinable into the for statement. The in-loop
        // rereads by TFORLOOP/TFORCALL are loop bookkeeping, not chain uses.
        // (5.4 has a dedicated TFORPREP for this; see below.)
        int target = line + 1 + code.offset(line);
        if(!kflag && target >= 1 && target <= length && code.op(target) == tforTarget && code.offset(line) >= 0) {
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
        if(kflag) {
          use(A, 0);
          use(B, 0);
        } else {
          useK(B, 0);
          useK(C, 0);
        }
        break;
      case EQK:
      case EQI:
      case LTI:
      case LEI:
      case GTI:
      case GEI:
        use(A, 0);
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
      case RETURN0:
        break;
      case RETURN1:
        use(A, 0);
        break;
      case FORPREP:
        // The loop consumes init/limit/step here; the control register writes
        // (here and at FORLOOP) are loop bookkeeping.
        use(A, 0);
        use(A + 1, 0);
        use(A + 2, 0);
        def(A, DEF_LOOP);
        if(kflag) def(A + 3, DEF_LOOP); // 5.4: enters the body directly
        break;
      case FORLOOP:
        def(A, DEF_LOOP);
        def(A + 3, DEF_LOOP);
        break;
      case TFORPREP:
        // Lua 5.0: jumps to its TFORLOOP; Lua 5.4: jumps to its TFORCALL.
        // Either way the loop state is consumed here.
        for(int i = 0; i < (kflag ? tforInternal : 3); i++) {
          use(A + i, USE_LOOPSETUP);
        }
        break;
      case TFORCALL:
        for(int index = 1; index <= C; index++) {
          def(A + tforInternal - 1 + index, DEF_LOOP);
        }
        break;
      case TFORLOOP:
        if(kflag) {
          def(A + 2, DEF_LOOP); // 5.4: refreshes the control variable
        } else if(tforTarget == Op.TFORCALL) {
          def(A, DEF_LOOP); // 5.2/5.3 back-jump form
        } else {
          for(int index = 1; index <= C; index++) {
            def(A + 2 + index, DEF_LOOP);
          }
        }
        break;
      case SETLIST: {
        use(A, USE_STORE);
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
        use(A, USE_STORE);
        int n = code.Bx(line) % 32;
        int last = code.op(line) == Op.SETLISTO ? registers - 1 : A + n + 1;
        for(int register = A + 1; register <= last; register++) {
          use(register, code.op(line) == Op.SETLISTO ? USE_OPEN : 0);
        }
        break;
      }
      case VARARG: {
        int count = kflag ? C : B;
        if(count == 0) {
          for(int register = A; register < registers; register++) {
            def(register, DEF_OPEN);
          }
        } else if(count == 2) {
          def(A, 0);
        } else {
          for(int register = A; register <= A + count - 2; register++) {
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
      case TBC:
      case EXTRAARG:
      case MMBIN:
      case MMBINI:
      case MMBINK:
      case VARARGPREP:
        break;
      default:
        break;
    }
  }

  /** A boolean load that is part of a compare-set pair (the boolean
   * materialization of a comparison): either it skips or its neighbor does. */
  private boolean isCompareSetLoadBool(int line) {
    if(code.isLoadBoolSkip(line)) return true;
    if(line > 1 && code.isLoadBoolSkip(line - 1)) return true;
    if(line < length && code.isLoadBoolSkip(line + 1)) return true;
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
    int site = java.util.Arrays.binarySearch(lines, 1, lines.length, line);
    return site < 0 ? -1 : site;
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
      // A TESTSET (which ends its block) only sets its register if it goes on
      // to the JMP after it; what holds if it skips that, where different.
      BitSet[] outSkip = new BitSet[blockCount];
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
            boolean skips = outSkip[pred.index] != null && block.begin == pred.end + 2;
            newIn.or(skips ? outSkip[pred.index] : out[pred.index]);
          }
          in[block.index] = newIn;
          BitSet newOut = (BitSet) newIn.clone();
          BitSet newSkip = null;
          int lastDef = -1;
          for(int line = block.begin; line <= block.end; line++) {
            int site = hasDef(register, line) ? defSiteAt(register, line) : -1;
            if(site < 0) continue;
            if(line == block.end && code.isConditional(line)) {
              newSkip = (BitSet) newIn.clone();
              if(lastDef >= 0) {
                newSkip.clear();
                newSkip.set(lastDef);
              }
            }
            lastDef = site;
          }
          if(lastDef >= 0) {
            newOut.clear();
            newOut.set(lastDef);
          }
          if(!newOut.equals(out[block.index]) || newSkip != null && !newSkip.equals(outSkip[block.index])) {
            outSkip[block.index] = newSkip;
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

  // ==== Expressions compiled to jumps ====

  /**
   * An expression like {@code a.b and c or d}, evaluated by the lines
   * [begin, end) into {@link #register}. Although it writes that register
   * several times and tests it in between, only the final value is ever a
   * variable or an operand.
   */
  private static class ValueRegion {
    final int register;
    final int begin;
    /** The line that sets the register for the last time. */
    final int last;
    final int end;

    ValueRegion(int register, int begin, int last, int end) {
      this.register = register;
      this.begin = begin;
      this.last = last;
      this.end = end;
    }

    boolean contains(int line) {
      return begin <= line && line < end;
    }
  }

  /** The region that ends right before each line, or null. */
  private ValueRegion[] regionBefore;
  /** The first line from each one on that a region ends before. */
  private int[] nextRegion;
  /** The longest region that starts at each line, or null. */
  private ValueRegion[] regionFrom;

  /** Tests in a region of a value that the region itself computed. */
  private boolean[] operandTest;
  /** Stores by the constructor of a table that is an operand of a region's value. */
  private boolean[] operandStore;

  private void findValueRegions() {
    regionBefore = new ValueRegion[length + 2];
    regionFrom = new ValueRegion[length + 2];
    operandTest = new boolean[length + 2];
    operandStore = new boolean[length + 2];
    int[] firstJumpTo = new int[length + 2];
    for(int line = length; line >= 1; line--) {
      if(code.op(line) == Op.JMP) {
        int target = line + 1 + code.offset(line);
        if(target >= 1 && target <= length) firstJumpTo[target] = line;
      }
    }
    int[][] webLastUse = new int[registers][];
    for(int register = 0; register < registers; register++) {
      webLastUse[register] = new int[defLines[register].length];
    }
    for(int line = 1; line <= length; line++) {
      for(int i = 0; i < useRegs[line].length; i++) {
        int register = useRegs[line][i];
        webLastUse[register][find(register, webAtUse[line][i])] = line;
      }
    }
    boolean[] tried = new boolean[length + 2];
    for(int line = 1; line < length; line++) {
      if(code.isLoadBoolSkip(line)) {
        tried[Math.min(line + 2, length + 1)] = true;
      } else if(!cfg.isPhantom(line) && code.isConditional(line)) {
        int end = line + 2 + code.offset(line + 1);
        if(end > line + 2) tried[Math.min(end, length + 1)] = true;
      }
    }
    // (A value inside of another one ends first, and is needed to judge that.)
    for(int end = 1; end <= length; end++) {
      if(!tried[end]) continue;
      ValueRegion region = findValueRegion(end, firstJumpTo, webLastUse);
      if(region == null) continue;
      regionBefore[end] = region;
      regionFrom[region.begin] = region;
      int result = defSiteAt(region.register, region.last);
      if(webLastUse[region.register][find(region.register, result)] == 0) {
        // Nothing reads the value, so nothing has shown yet that the operands
        // are all assigned to the same variable.
        for(int l = region.begin; l < end; l++) {
          if(cfg.isPhantom(l) || !hasDef(region.register, l)) continue;
          int site = defSiteAt(region.register, l);
          int lastUse = webLastUse[region.register][find(region.register, site)];
          if(lastUse == 0 || lastUse < end && isTestOf(lastUse, region.register)
              && lastUse + 2 + code.offset(lastUse + 1) == end) {
            union(region.register, result, site);
          }
        }
      }
      boolean defined = false;
      for(int l = region.begin; l < end; l++) {
        if(defined && isTestOf(l, region.register)) operandTest[l] = true;
        if(defined && code.isTableStore(l) && code.A(l) == region.register) operandStore[l] = true;
        defined |= hasDef(region.register, l);
      }
    }
    nextRegion = new int[length + 3];
    nextRegion[length + 2] = nextRegion[length + 1] = length + 1;
    for(int line = length; line >= 0; line--) {
      nextRegion[line] = regionBefore[line] != null ? line : nextRegion[line + 1];
    }
  }

  private ValueRegion findValueRegion(int end, int[] firstJumpTo, int[][] webLastUse) {
    int last = end - 1;
    while(last > 0 && (cfg.isPhantom(last) || isSuffix(last))) last--;
    int start = last;
    if(last >= 1 && code.isTableStore(last)) {
      // A table's constructor continues after the table is created.
      int table = code.A(last);
      while(last >= 1 && !(isNewTable(last) && code.A(last) == table)) {
        if(!code.isTableStore(last) && !code.writesOnlyAtOrAbove(last, table + 1)) return null;
        last--;
      }
    }
    if(last < 1 || defRegs[last].length != 1) return null;
    int register = defRegs[last][0];
    // Extend it backwards as far as there is nothing but expression code. It
    // can begin wherever nothing from before jumps into the middle of it.
    int begin = -1;
    int firstSource = end;
    boolean hasTest = false;
    for(int line = start; line >= 1; line--) {
      // The booleans a comparison chooses from (one may be unreachable).
      if(code.isLoadBoolSkip(line)) hasTest = true;
      if(cfg.isPhantom(line)) continue;
      if(!code.writesOnlyAtOrAbove(line, register)
          && !(code.isTableStore(line) && code.A(line) >= register && storesToNewTable(line))) break;
      if(code.op(line) == Op.JMP) {
        int target = line + 1 + code.offset(line);
        if(target > end || target <= line) break;
        // Within an expression, a jump would skip the test of an operand that
        // it already decides. This one comes from an if-statement before it.
        if(target < end && isTestOf(target, register) && code.op(target) != Op.TESTSET) break;
        // Without a test, only the last operand skips something: the booleans
        // of comparisons that come after it.
        if(!(line > 1 && code.isConditional(line - 1)) && !code.isLoadBoolSkip(line + 1)) break;
        // The evaluation only ends early with the operand it just tested.
        if(target == end && line > 1 && code.isConditional(line - 1)) {
          if(!isTestOf(line - 1, register)) break;
          hasTest = true;
        }
      }
      if(line != last && !isConsumed(line, register, last, end, webLastUse)) break;
      // (Nor can it begin with a test of what the register already contains.)
      boolean testsEarlier = isTestOf(line, register) && code.op(line) != Op.TESTSET;
      if(hasTest && firstSource >= line && !testsEarlier && !(line > 1 && code.isConditional(line - 1))) {
        begin = line;
      }
      if(firstJumpTo[line] != 0) firstSource = Math.min(firstSource, firstJumpTo[line]);
    }
    return begin < 0 ? null : new ValueRegion(register, begin, last, end);
  }

  /** Whether a table store can be a constructor's; other ones are statements. */
  private boolean storesToNewTable(int line) {
    int table = code.A(line);
    int site = java.util.Arrays.binarySearch(defLines[table], line);
    int before = (site < 0 ? -site - 1 : site) - 1;
    return before > 0 && isNewTable(defLines[table][before]);
  }

  /** Whether the line only completes the instruction before it. */
  private boolean isSuffix(int line) {
    Op op = code.op(line);
    return op == Op.EXTRAARG || op == Op.MMBIN || op == Op.MMBINI || op == Op.MMBINK;
  }

  /** Whether a conditional tests the register, or puts what it tests there. */
  private boolean isTestOf(int line, int register) {
    Op op = code.op(line);
    return (op == Op.TEST || op == Op.TESTSET || op == Op.TEST50) && code.A(line) == register;
  }

  /**
   * Whether what {@code line} defines is used by the rest of the expression
   * that ends with {@code last}, and nowhere else.
   */
  private boolean isConsumed(int line, int result, int last, int end, int[][] webLastUse) {
    boolean isTest = isTestOf(line, result) && code.op(line) != Op.TESTSET;
    if(isTest || hasDef(result, line) && !isNewTable(line)) {
      // An operand is read once, by a test or as part of a larger one, and
      // then the next operand replaces it. Otherwise it is a variable's value.
      int reads = isTest ? 1 : 0;
      for(int next = line + 1; next < end; next++) {
        if(cfg.isPhantom(next)) continue;
        for(int register : useRegs[next]) {
          if(register == result && ++reads > 1) return false;
        }
        if(hasDef(result, next)) break;
      }
    }
    for(int register : defRegs[line]) {
      int web = find(register, defSiteAt(register, line));
      if(register == result && web == find(result, defSiteAt(result, last))) continue;
      // So is a value that is read more than once.
      int reads = 0;
      for(int next = line + 1; next < end && reads < 2; next++) {
        for(int i = 0; i < useRegs[next].length; i++) {
          if(useRegs[next][i] != register || find(register, webAtUse[next][i]) != web) continue;
          if((useFlags[next][i] & USE_STORE) != 0 && isNewTable(line)) continue;
          if(isOperandTest(register, next) || operandStore[next]) continue;
          // Only a variable is copied to pass it on; an operand is computed
          // where it is needed.
          if(code.op(next) == Op.MOVE && code.A(next) > register) return false;
          reads++;
        }
      }
      if(reads > 1) return false;
      if(webLastUse[register][web] >= end) return false;
      if(webLastUse[register][web] <= line && code.op(line) != Op.TESTSET && !code.isLoadBool(line)) return false;
    }
    return true;
  }

  /**
   * Whether the use at {@code line} only decides which operand of an
   * expression becomes its value.
   */
  private boolean isOperandTest(int register, int line) {
    return operandTest[line] && isTestOf(line, register);
  }

  /** The region that computes the chain's first value, or null. */
  private ValueRegion getFirstRegion(Chain chain) {
    int first = Integer.MAX_VALUE;
    int last = 0;
    if(chain.defs.isEmpty()) return null;
    for(int line : chain.defs) {
      first = Math.min(first, line);
      last = Math.max(last, line);
    }
    ValueRegion best = null;
    for(int end = nextRegion[first + 1]; end <= length; end = nextRegion[end + 1]) {
      ValueRegion region = regionBefore[end];
      if(region.last > last) break;
      if(region.register == chain.register && region.contains(first)
          && chain.defs.contains(region.last)) {
        best = region;
      }
    }
    return best;
  }

  // ==== Statement-boundary detection (contiguity walk) ====

  private boolean[][] gapCrossing; // [register][web root]
  /** Stores by a table constructor. */
  private boolean[] constructorStore;

  /**
   * For every consuming line, walk backwards through its basic block
   * collecting the registers its operands transitively come from. luac
   * evaluates an expression as one contiguous instruction run, so an operand
   * whose definition lies before the first non-contributing instruction
   * survived a statement boundary -- its web must be a named local, or
   * inlining it would move its computation across other statements.
   */
  private void markGapCrossings() {
    constructorStore = new boolean[length + 1];
    for(int line = 1; line <= length; line++) {
      if(!isNewTable(line)) continue;
      int end = findConstructorEnd(code.A(line), line);
      for(int store = line + 1; store <= end; store++) {
        if(code.isTableStore(store) && code.A(store) == code.A(line)) constructorStore[store] = true;
      }
    }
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
      // (Where the table of a constructor comes from has no influence, and
      // looking for that from each of its stores would take forever.)
      int table = constructorStore[line] ? code.A(line) : -1;
      while(pendingCount > (table >= 0 && pending[table] ? 1 : 0) && pline >= 1) {
        if(pline < block.begin) {
          // An operand with jumps of its own is still part of the expression.
          ValueRegion region = regionBefore[block.begin];
          if(region == null || !pending[region.register]) break;
          pending[region.register] = false;
          pendingCount--;
          for(int l = region.begin; l < region.end; l++) {
            for(int register : useRegs[l]) {
              if(register < region.register && !pending[register]) {
                pending[register] = true;
                pendingCount++;
              }
            }
          }
          block = cfg.blockAt(region.begin);
          pline = region.begin - 1;
          continue;
        }
        if(!cfg.isPhantom(pline)) {
          boolean contributes = false;
          for(int register : defRegs[pline]) {
            if(pending[register]) contributes = true;
          }
          // A store into a pending table is that table's constructor being
          // filled: part of the same expression, not a statement boundary.
          if(!contributes && code.isTableStore(pline) && pending[code.A(pline)]) {
            contributes = true;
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
        // (A constructor's store does not end the expression with the table.)
        if(constructorStore[l] && (useFlags[l][i] & USE_STORE) != 0) continue;
        if(regs[i] == register) {
          gapCrossing[register][find(register, webAtUse[l][i])] = true;
        }
      }
    }
  }

  // ==== Chain construction and classification ====

  private List<Chain> buildChains() {
    List<Chain> chains = new ArrayList<Chain>();
    chainOf = new Chain[registers][];
    for(int register = 0; register < registers; register++) {
      // Parameters keep a single whole-register chain.
      if(register < paramCount) {
        for(int site = 1; site < defLines[register].length; site++) {
          union(register, 0, site);
        }
      } else if(capturedRegister[register]) {
        unionCapturedDefs(register);
      }
      int siteCount = defLines[register].length;
      Chain[] byRoot = new Chain[siteCount];
      chainOf[register] = byRoot;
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
            byRoot[root].useFlagList.add(useFlags[line][i]);
            if((useFlags[line][i] & USE_CAPTURE) != 0) {
              byRoot[root].captured = true;
            }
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
    mergeUninitializedLocals(chains);
    mergeOverlappingLocals(chains);
    computeRanges(chains);
    return chains;
  }

  private void classify(Chain chain, int register, int root) {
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
    int reads = readCount(chain);
    ValueRegion region = getFirstRegion(chain);
    if(region != null) {
      for(int line : chain.defs) {
        if(!region.contains(line)) region = null;
        if(region == null) break;
      }
    }
    if((flags & DEF_SET) != 0 || region != null) {
      // A TESTSET/compare-set group writes its target from several branch
      // arms that merge at the consumer; branch structure machinery (SetBlock
      // and friends) reassembles it as one expression, so multi-def and
      // cross-block do not disqualify inlining here.
      // (Without a region around all of them, they are separate assignments.)
      chain.kind = reads == 1 && region != null && !gapCrossing[register][root] ? Chain.TEMP : Chain.LOCAL;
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
    // (A use in another block is fine if only operands' jumps lie between.)
    if(useLine <= defLine) {
      chain.kind = Chain.LOCAL;
      return;
    }
    chain.kind = Chain.TEMP;
  }

  /**
   * Joins the definitions that a closure can observe with the variable it
   * captured. A closure refers to the register itself, so every write from the
   * capture on is to the same variable -- until luac closes the register's
   * upvalue, where the block that declared the variable is left; after that
   * the register is reused. So the writes to join are those that control can
   * reach from the capture without passing a close. (Writes from before the
   * capture belong to the variable only if their value reaches it, in which
   * case they are in its web already.) For-loop bookkeeping writes stay
   * separate LOOP chains: the loop machinery owns them, and folding them in
   * would turn the variable into loop scratch.
   */
  private void unionCapturedDefs(int register) {
    for(int line = 1; line <= length; line++) {
      for(int i = 0; i < useRegs[line].length; i++) {
        if(useRegs[line][i] == register && (useFlags[line][i] & USE_CAPTURE) != 0) {
          unionReachableDefs(register, line, webAtUse[line][i]);
        }
      }
    }
  }

  private void unionReachableDefs(int register, int capture, int web) {
    boolean[] seen = new boolean[length + 1];
    java.util.ArrayDeque<Integer> queue = new java.util.ArrayDeque<Integer>();
    queue.add(capture);
    while(!queue.isEmpty()) {
      int line = queue.poll();
      int site = hasDef(register, line) ? defSiteAt(register, line) : -1;
      if(site >= 0 && (defSiteFlags[register][site] & DEF_LOOP) == 0) {
        // (At the capture itself, this is `local function f` calling itself.)
        union(register, web, site);
      }
      if(closes(line, register)) continue;
      for(int next : cfg.successors(line)) {
        if(seen[next]) continue;
        seen[next] = true;
        queue.add(next);
      }
    }
  }

  /** Whether the line closes the register's upvalue: a CLOSE, or a 5.2/5.3 JMP with A. */
  private boolean closes(int line, int register) {
    Op op = code.op(line);
    if(op == Op.CLOSE) return code.A(line) <= register;
    return closeJump && op == Op.JMP && code.A(line) != 0 && code.A(line) - 1 <= register;
  }

  /**
   * The chain's reads, not counting a table constructor's own entry stores:
   * when the chain's single definition is a NEWTABLE, the SETTABLE/SETFIELD/
   * SETLIST instructions writing into it are the constructor being filled,
   * and the table is only read where it is finally consumed.
   */
  private int readCount(Chain chain) {
    if(chain.constructorEnd < 0) {
      chain.constructorEnd = findConstructorEnd(chain);
    }
    int reads = 0;
    boolean tested = false;
    for(int i = 0; i < chain.uses.size(); i++) {
      if((chain.useFlagList.get(i) & USE_STORE) != 0 && chain.uses.get(i) <= chain.constructorEnd) continue;
      if((chain.useFlagList.get(i) & USE_STORE) != 0 && operandStore[chain.uses.get(i)]) continue;
      if(isOperandTest(chain.register, chain.uses.get(i))) {
        tested = true;
        continue;
      }
      reads++;
    }
    // An operand that only decides about the others is still read by that,
    // unless the others are assigned to the same variable, which is unused.
    return reads == 0 && tested && getFirstRegion(chain) == null ? 1 : reads;
  }

  /**
   * The last line of the table constructor that defines the chain, or the
   * definition line if the chain is not a lone NEWTABLE. The constructor is
   * the run of stores into the new table that directly follows it, with only
   * the computation of their values (writes to higher registers) in between;
   * a call for effect, a store elsewhere or a write to a lower register is
   * another statement. luac's NEWTABLE size hints count exactly the
   * constructor's entries, so the run also stops once they are used up --
   * a later {@code t.x = v} on a hinted-full table is an assignment.
   */
  private int findConstructorEnd(Chain chain) {
    if(chain.defs.size() != 1) return -1;
    return findConstructorEnd(chain.register, chain.defs.get(0));
  }

  private int findConstructorEnd(int table, int def) {
    if(!isNewTable(def)) return def;
    int capacity = tableCapacity(def);
    int entries = 0;
    int last = def;
    for(int line = def + 1; line <= length; line++) {
      if(cfg.isPhantom(line)) continue;
      ValueRegion value = regionFrom[line];
      if(value != null && value.register > table && value.end > line) {
        line = value.end - 1;
        continue;
      }
      // Other jumps are a statement's.
      if(code.op(line) == Op.JMP || code.isConditional(line)) break;
      // Nothing inside of a constructor can refer to the table.
      boolean isRead = false;
      for(int i = 0; i < useRegs[line].length; i++) {
        isRead |= useRegs[line][i] == table && (useFlags[line][i] & USE_STORE) == 0;
      }
      if(isRead) break;
      if(code.isTableStore(line) && code.A(line) == table) {
        entries += storeEntries(line);
        if(entries > capacity) break;
        last = line;
      } else if(!code.writesOnlyAtOrAbove(line, table + 1)
          // (An entry can be a table with a constructor of its own.)
          && !(code.isTableStore(line) && code.A(line) > table)) {
        break;
      }
    }
    return last;
  }

  /**
   * Entries a store writes into its table: the array part of a SETLIST (an
   * open, multiple-value SETLIST counts none) or one keyed entry.
   */
  private int storeEntries(int line) {
    switch(code.op(line)) {
      case SETLIST:
        return code.B(line);
      case SETLIST50:
        return code.Bx(line) % 32 + 1;
      case SETLISTO:
        return 0;
      default:
        return 1;
    }
  }

  /** The array + hash size hints of the NEWTABLE at {@code line}. */
  private int tableCapacity(int line) {
    int B = code.B(line);
    int C = code.C(line);
    if(code.op(line) == Op.NEWTABLE50) {
      return unluac.decompile.Decompiler.fb2int50(B) + (1 << C);
    } else if(kflag) {
      int arraySize = C;
      if(code.k(line) != 0 && line + 1 <= length) {
        arraySize += code.Ax(line + 1) * 256;
      }
      return arraySize + (B == 0 ? 0 : 1 << (B - 1));
    } else {
      return unluac.decompile.Decompiler.fb2int(B) + unluac.decompile.Decompiler.fb2int(C);
    }
  }

  private boolean isNewTable(int line) {
    Op op = code.op(line);
    return op == Op.NEWTABLE || op == Op.NEWTABLE50;
  }

  private boolean rootHasEntry(int register, int root) {
    return find(register, 0) == root && register >= paramCount;
  }

  /**
   * After {@code local x} (or {@code local x = 0}), x is often assigned on
   * every path before it is read. The initial value is then a chain of its own
   * that nothing reads, while the assignments have no first one that comes
   * before all the others. Joins the two, since that is where the variable was
   * declared.
   */
  private void mergeUninitializedLocals(List<Chain> chains) {
    for(int i = 0; i < chains.size(); i++) {
      Chain chain = chains.get(i);
      if(chain.kind != Chain.LOCAL || chain.entryFallback || chain.defs.size() < 2) continue;
      int first = first(chain);
      chain.begin = first;
      boolean dominates = firstDefDominates(chain);
      chain.begin = 0;
      if(dominates) continue;
      // It has to be the register's last activity before the chain.
      Chain previous = null;
      for(Chain other : chains) {
        if(other == chain || other.register != chain.register || first(other) >= first) continue;
        if(previous == null || last(other) > last(previous)) previous = other;
      }
      if(previous == null || !previous.uses.isEmpty() || previous.defs.size() != 1) continue;
      int nil = previous.defs.get(0);
      chain.defs.add(nil);
      chain.begin = nil;
      dominates = firstDefDominates(chain);
      chain.begin = 0;
      if(!dominates) {
        chain.defs.remove(chain.defs.size() - 1);
        continue;
      }
      int index = chains.indexOf(previous);
      chains.remove(index);
      if(index < i) i--;
    }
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
      ValueRegion region = chain.begin > 0 ? getFirstRegion(chain) : null;
      if(region != null) chain.begin = region.begin;
      // The first def must dominate every other member for the declaration to
      // be in scope at each of them; otherwise declare at function top.
      if(chain.begin > 0 && !firstDefDominates(chain)) {
        chain.begin = 0;
      }
      if(region != null && chain.begin > 0) {
        // The variable only exists once the whole expression is evaluated.
        chain.begin = region.end - 1;
        chain.end = Math.max(chain.end, chain.begin);
      }
      if(chain.begin == 0) {
        ValueRegion firstRegion = getFirstRegion(chain);
        int first = first(chain);
        if(firstRegion != null) {
          chain.activeBegin = firstRegion.end - 1;
        } else if(chain.defs.contains(first)) {
          chain.activeBegin = first;
        } else {
          chain.activeBegin = Math.max(0, first - 1);
        }
        int next = Integer.MAX_VALUE;
        for(Chain other : byRegister.get(chain.register)) {
          if(other != chain && first(other) > last(chain)) next = Math.min(next, first(other));
        }
        chain.activeEnd = Math.max(chain.activeBegin, statementEnd(last(chain), next));
        chain.end = outerScopeEnd;
        chain.activityLimit = outerScopeEnd;
        continue;
      }
      // A table local comes into scope once its constructor is complete, so
      // the constructor's own stores see the literal rather than the local
      // (luac starts the debug scope there too).
      if(chain.constructorEnd < 0) chain.constructorEnd = findConstructorEnd(chain);
      if(chain.constructorEnd > chain.begin && chain.constructorEnd < last(chain)) {
        chain.begin = chain.constructorEnd;
      }
      int next = Integer.MAX_VALUE;
      for(Chain other : byRegister.get(chain.register)) {
        if(other == chain) continue;
        int firstOther = first(other);
        if(firstOther > chain.end) next = Math.min(next, firstOther);
      }
      chain.end = Math.min(statementEnd(chain.end, next), outerScopeEnd);
      chain.activityLimit = next == Integer.MAX_VALUE ? outerScopeEnd : Math.min(next - 1, outerScopeEnd);
    }
  }

  /**
   * The line where the statement containing {@code line} ends. A local's last
   * use is often an operand load feeding a later instruction of the same
   * statement -- the MOVE of a call argument, a table constructor value, an
   * operand of a stored expression -- and the local must stay in scope
   * through that consumer: a tight scope ending at the load would close its
   * do..end before the statement that reads the variable. Follows the
   * single-use temporaries defined here forward within the basic block, never
   * reaching {@code limit} (the register's next activity).
   */
  private int statementEnd(int line, int limit) {
    int cur = line;
    while(cur >= 1 && cur <= length) {
      int next = -1;
      for(int register : defRegs[cur]) {
        int site = defSiteAt(register, cur);
        if(site < 0) continue;
        Chain chain = chainOf[register][find(register, site)];
        if(chain == null || chain.kind != Chain.TEMP || chain.uses.size() != 1) continue;
        int use = chain.uses.get(0);
        if(use > cur && use < limit && cfg.blockAt(use) == cfg.blockAt(cur)) {
          next = Math.max(next, use);
        }
      }
      if(next < 0) break;
      cur = next;
    }
    return cur;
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
      // One half of a comparison's boolean pair can be unreachable.
      if(!cfg.isReachable(cfg.blockAt(line))) continue;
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
