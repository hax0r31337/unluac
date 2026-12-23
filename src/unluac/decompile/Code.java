package unluac.decompile;

import unluac.parse.LFunction;

public class Code {
  
  public static CodeExtract Code51 = new CodeExtract() {

    @Override
    public int extract_A(int codepoint) {
      return (codepoint >> 6) & 0x0000000FF;
    }

    @Override
    public int extract_C(int codepoint) {
      return (codepoint >> 14) & 0x000001FF;
    }

    @Override
    public int extract_B(int codepoint) {
      return codepoint >>> 23;
    }

    @Override
    public int extract_Bx(int codepoint) {
      return codepoint >>> 14;
    }

    @Override
    public int extract_sBx(int codepoint) {
      return (codepoint >>> 14) - 131071;
    }

    @Override
    public int extract_op(int codepoint) {
      return codepoint & 0x0000003F;
    }

  };
  
  /**
   * Lua 5.4 instruction layout (lopcodes.h): op 7 bits, A 8, k 1, B 8, C 8;
   * Bx = k..C (17 bits), Ax and sJ = A..C (25 bits); sBx, sJ, sB and sC are
   * stored with an excess-K bias.
   */
  public static CodeExtract Code54 = new CodeExtract() {

    @Override
    public int extract_A(int codepoint) {
      return (codepoint >>> 7) & 0xFF;
    }

    @Override
    public int extract_C(int codepoint) {
      return (codepoint >>> 24) & 0xFF;
    }

    @Override
    public int extract_B(int codepoint) {
      return (codepoint >>> 16) & 0xFF;
    }

    @Override
    public int extract_Bx(int codepoint) {
      return codepoint >>> 15;
    }

    @Override
    public int extract_sBx(int codepoint) {
      return (codepoint >>> 15) - 65535;
    }

    @Override
    public int extract_op(int codepoint) {
      return codepoint & 0x7F;
    }

    @Override
    public int extract_k(int codepoint) {
      return (codepoint >>> 15) & 1;
    }

    @Override
    public int extract_Ax(int codepoint) {
      return codepoint >>> 7;
    }

    @Override
    public int extract_sJ(int codepoint) {
      return (codepoint >>> 7) - 16777215;
    }

    @Override
    public int extract_sB(int codepoint) {
      return extract_B(codepoint) - 127;
    }

    @Override
    public int extract_sC(int codepoint) {
      return extract_C(codepoint) - 127;
    }

  };
  
  private final CodeExtract extractor;
  private final OpcodeMap map;
  private final int[] code;
  private final boolean loopOffsetsUnsigned;
  
  public Code(LFunction function) {
    this.code = function.code;
    map = function.header.version.getOpcodeMap();
    extractor = function.header.extractor;
    loopOffsetsUnsigned = function.header.version.usesUnsignedLoopOffsets();
  }
  
  //public boolean reentered = false;
  
  public Op op(int line) {
    /*if(!reentered) {
      reentered = true;
      System.out.println("line " + line + ": " + toString(line));
      reentered = false;
    }*/
    return map.get(opcode(line));
  }
  
  public int opcode(int line) {
    return extractor.extract_op(code[line - 1]);
  }
  
  public int k(int line) {
    return extractor.extract_k(code[line - 1]);
  }
  
  public int Ax(int line) {
    return extractor.extract_Ax(code[line - 1]);
  }
  
  public int sJ(int line) {
    return extractor.extract_sJ(code[line - 1]);
  }
  
  public int sB(int line) {
    return extractor.extract_sB(code[line - 1]);
  }
  
  public int sC(int line) {
    return extractor.extract_sC(code[line - 1]);
  }
  
  /**
   * The relative jump distance of a control-transfer instruction (JMP,
   * FORPREP, FORLOOP, TFORPREP, TFORLOOP), normalized so that the target is
   * always {@code line + 1 + offset(line)}: the Lua 5.0-5.3 sBx convention.
   * Lua 5.4 encodes JMP with the wider sJ and the loop instructions with an
   * unsigned Bx whose direction is implied by the opcode; this hides that.
   */
  public int offset(int line) {
    if(!loopOffsetsUnsigned) {
      return sBx(line);
    }
    Op op = op(line);
    if(op == null) {
      return sBx(line);
    }
    switch(op) {
      case JMP:
        return sJ(line);
      case FORPREP:
      case TFORPREP:
        return Bx(line);
      case FORLOOP:
      case TFORLOOP:
        return -Bx(line);
      default:
        return sBx(line);
    }
  }
  
  /**
   * Whether the instruction loads a boolean into a register: LOADBOOL
   * (Lua 5.0-5.3) or one of Lua 5.4's LOADFALSE/LFALSESKIP/LOADTRUE.
   */
  public boolean isLoadBool(int line) {
    Op op = op(line);
    return op == Op.LOADBOOL || op == Op.LOADFALSE || op == Op.LFALSESKIP || op == Op.LOADTRUE;
  }
  
  /**
   * Whether the instruction is a boolean load that also skips the following
   * instruction (LOADBOOL with C != 0, or LFALSESKIP) -- the first half of a
   * compare-and-set pair.
   */
  public boolean isLoadBoolSkip(int line) {
    Op op = op(line);
    if(op == Op.LOADBOOL) {
      return C(line) != 0;
    }
    return op == Op.LFALSESKIP;
  }
  
  /**
   * Whether the instruction is part of an expression evaluation whose result
   * registers all sit at or above {@code base}: a register write there, or a
   * non-writing instruction that can occur inside an expression (a
   * conditional, its jump, metamethod dispatch, EXTRAARG). Stores, calls for
   * effect, returns and loop instructions end the run.
   */
  public boolean writesOnlyAtOrAbove(int line, int base) {
    Op op = op(line);
    if(op == null) return false;
    switch(op) {
      case MOVE:
      case LOADK:
      case LOADKX:
      case LOADI:
      case LOADF:
      case LOADBOOL:
      case LOADFALSE:
      case LFALSESKIP:
      case LOADTRUE:
      case LOADNIL:
      case GETUPVAL:
      case GETTABUP:
      case GETGLOBAL:
      case GETTABLE:
      case GETI:
      case GETFIELD:
      case NEWTABLE:
      case NEWTABLE50:
      case SELF:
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
      case UNM:
      case NOT:
      case LEN:
      case BNOT:
      case CONCAT:
      case CLOSURE:
      case TESTSET:
      case VARARG:
        return A(line) >= base;
      case CALL:
        return C(line) != 1 && A(line) >= base;
      case EXTRAARG:
      case MMBIN:
      case MMBINI:
      case MMBINK:
      case JMP:
      case EQ:
      case LT:
      case LE:
      case EQK:
      case EQI:
      case LTI:
      case LEI:
      case GTI:
      case GEI:
      case TEST:
      case TEST50:
        return true;
      default:
        return false;
    }
  }
  
  /** Whether the instruction is a comparison or test (always followed by a JMP). */
  public boolean isConditional(int line) {
    Op op = op(line);
    if(op == null) return false;
    switch(op) {
      case EQ:
      case LT:
      case LE:
      case TEST:
      case TESTSET:
      case TEST50:
      case EQK:
      case EQI:
      case LTI:
      case LEI:
      case GTI:
      case GEI:
        return true;
      default:
        return false;
    }
  }

  /** Whether the instruction stores into the table held in register A. */
  public boolean isTableStore(int line) {
    Op op = op(line);
    if(op == null) return false;
    switch(op) {
      case SETTABLE:
      case SETI:
      case SETFIELD:
      case SETLIST:
      case SETLIST50:
      case SETLISTO:
        return true;
      default:
        return false;
    }
  }
  
  /** The value loaded by a boolean load (see {@link #isLoadBool}). */
  public boolean loadBoolValue(int line) {
    Op op = op(line);
    if(op == Op.LOADBOOL) {
      return B(line) != 0;
    }
    return op == Op.LOADTRUE;
  }
  
  public int A(int line) {
    return extractor.extract_A(code[line - 1]);
  }
  
  public int C(int line) {
    return extractor.extract_C(code[line - 1]);
  }
  
  public int B(int line) {
    return extractor.extract_B(code[line - 1]);
  }
  
  public int Bx(int line) {
    return extractor.extract_Bx(code[line - 1]);
  }
  
  public int sBx(int line) {
    return extractor.extract_sBx(code[line - 1]);
  }

  public int codepoint(int line) {
    return code[line - 1];
  }
  
  public int length() {
    return code.length;
  }
  
  public String toString(int line) {
    return op(line).codePointToString(codepoint(line), extractor);
  }
  
}
