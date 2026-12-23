package unluac.decompile;

import unluac.Version;
import unluac.parse.LFunction;

/**
 * Details of the bytecode that a modified Lua 5.4 may have changed without
 * changing the version number in the header, inferred from the chunk's own
 * code. At least one game engine ships a 5.4 whose generic for-loops keep
 * five hidden registers instead of four, and whose metamethod events are
 * numbered one higher (so its {@code x - 1} looks like {@code x * 1}).
 */
public class Dialect {

  private static final int UNKNOWN = Integer.MIN_VALUE;

  /** Hidden registers before a generic for-loop's declared variables. */
  public final int tforInternal;
  /** What this chunk adds to the metamethod event numbers of ltm.h. */
  public final int eventShift;

  public Dialect(Version version, LFunction main) {
    int internal = version.getTForInternalRegisters();
    int shift = 0;
    if(version.usesConstantFlag()) {
      Evidence evidence = new Evidence();
      evidence.collect(main);
      boolean modified = evidence.tforInternal == internal + 1 || evidence.eventShift == 1;
      if(evidence.tforInternal == internal + 1 || (evidence.tforInternal == UNKNOWN && modified)) {
        internal++;
      }
      if(evidence.eventShift == 1 || (evidence.eventShift == UNKNOWN && modified)) {
        shift = 1;
      }
    }
    tforInternal = internal;
    eventShift = shift;
  }

  /** The first conclusive instruction of either kind in the chunk. */
  private static class Evidence {
    int tforInternal = UNKNOWN;
    int eventShift = UNKNOWN;

    void collect(LFunction function) {
      Code code = new Code(function);
      for(int line = 2; line <= code.length(); line++) {
        Op op = code.op(line);
        if(op == Op.TFORPREP && tforInternal == UNKNOWN) {
          int last = lastPadded(code, line - 1);
          // Between the iterator call's first result and the loop variables.
          int count = last - code.A(line) + 1;
          if(last >= 0 && (count == 4 || count == 5)) tforInternal = count;
        } else if((op == Op.MMBIN || op == Op.MMBINI || op == Op.MMBINK) && eventShift == UNKNOWN) {
          int event = event(code, line - 1, line);
          int difference = code.C(line) - event;
          if(event >= 0 && (difference == 0 || difference == 1)) eventShift = difference;
        }
      }
      for(LFunction child : function.functions) {
        collect(child);
      }
    }

    /**
     * The last register set by an instruction that adjusts the number of a
     * loop's initial values, or -1. (A plain value may be a surplus one.)
     */
    private static int lastPadded(Code code, int line) {
      switch(code.op(line)) {
        case CALL:
          return code.C(line) >= 3 ? code.A(line) + code.C(line) - 2 : -1;
        case VARARG:
          return code.C(line) >= 3 ? code.A(line) + code.C(line) - 2 : -1;
        case LOADNIL:
          return code.A(line) + code.B(line);
        default:
          return -1;
      }
    }

    /** The standard number of the event for an arithmetic instruction, or -1. */
    private static int event(Code code, int line, int mmLine) {
      switch(code.op(line)) {
        case ADD: case ADDK: return 6;
        case SUB: case SUBK: return 7;
        case MUL: case MULK: return 8;
        case MOD: case MODK: return 9;
        case POW: case POWK: return 10;
        case DIV: case DIVK: return 11;
        case IDIV: case IDIVK: return 12;
        case BAND: case BANDK: return 13;
        case BOR: case BORK: return 14;
        case BXOR: case BXORK: return 15;
        case SHL: return 16;
        case SHR: return 17;
        case ADDI:
          // x - 5 is compiled to the addition of -5, but keeps its operand.
          if(code.sC(line) == 0) return -1;
          return code.sB(mmLine) == code.sC(line) ? 6 : 7;
        default: return -1;
      }
    }
  }

}
