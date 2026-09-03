package unluac;

import unluac.decompile.Op;
import unluac.decompile.OpcodeMap;
import unluac.parse.LHeaderType;

public abstract class Version {

  public static final Version LUA50 = new Version50();
  public static final Version LUA51 = new Version51();
  public static final Version LUA52 = new Version52();
  public static final Version LUA53 = new Version53();
  public static final Version LUA54 = new Version54();
  
  protected final int versionNumber;
  
  protected Version(int versionNumber) {
    this.versionNumber = versionNumber;
  }
  
  public abstract LHeaderType getLHeaderType();
  
  public OpcodeMap getOpcodeMap() {
    return new OpcodeMap(versionNumber);
  }
  
  public abstract int getOuterBlockScopeAdjustment();

  /**
   * Whether a vararg function reserves a stack slot for the implicit {@code arg}
   * table (the Lua 5.0/5.1 {@code HASARG} convention, encoded as bit 0 of the
   * function's vararg flags). Lua 5.2+ dropped the {@code arg} table, so the
   * same bit is just an is-vararg marker and reserves no register.
   */
  public boolean usesImplicitArgRegister() {
    return versionNumber <= 0x51;
  }

  public abstract boolean usesOldLoadNilEncoding();
  
  /**
   * Lua 5.4: JMP carries a 25-bit sJ, and FORPREP/FORLOOP/TFORPREP/TFORLOOP
   * carry an unsigned Bx whose direction is fixed by the opcode. Earlier
   * versions use a signed sBx everywhere; see {@link unluac.decompile.Code#offset}.
   */
  public boolean usesUnsignedLoopOffsets() {
    return versionNumber >= 0x54;
  }
  
  /**
   * Lua 5.2/5.3: upvalues are closed by a JMP whose A field is the level
   * plus one (no CLOSE opcode). Such a jump may transfer no control of its
   * own: a no-op JMP at a block end, or one luac's jump-to-jump optimization
   * merged into the loop's back jump that immediately follows it.
   */
  public boolean usesCloseJump() {
    return versionNumber == 0x52 || versionNumber == 0x53;
  }
  
  /**
   * Lua 5.4: an RK(C) operand is a constant when the instruction's k flag is
   * set, and the table/arithmetic opcodes that read constants have dedicated
   * K/immediate forms. Earlier versions flag a constant operand by an index
   * at or above the register limit (see {@link unluac.decompile.Function#isConstant}).
   */
  public boolean usesConstantFlag() {
    return versionNumber >= 0x54;
  }
  
  /**
   * The number of hidden state registers a generic for-loop reserves before
   * its declared variables: iterator, state and control, plus in Lua 5.4 the
   * to-be-closed value.
   */
  public int getTForInternalRegisters() {
    return versionNumber >= 0x54 ? 4 : 3;
  }
  
  public abstract boolean usesInlineUpvalueDeclarations();
  
  public abstract Op getTForTarget();

  public abstract Op getForTarget();
  
  public abstract boolean isBreakableLoopEnd(Op op);
  
  public abstract boolean isAllowedPreceedingSemicolon();
  
  public abstract boolean isEnvironmentTable(String name);
  
}

class Version50 extends Version {

  Version50() {
    super(0x50);
  }

  @Override
  public LHeaderType getLHeaderType() {
    return LHeaderType.TYPE50;
  }

  @Override
  public int getOuterBlockScopeAdjustment() {
    return -1;
  }

  @Override
  public boolean usesOldLoadNilEncoding() {
    return true;
  }

  @Override
  public boolean usesInlineUpvalueDeclarations() {
    return true;
  }

  @Override
  public Op getTForTarget() {
    return Op.TFORLOOP;
  }

  @Override
  public Op getForTarget() {
    return Op.FORLOOP;
  }

  @Override
  public boolean isBreakableLoopEnd(Op op) {
    return op == Op.JMP || op == Op.FORLOOP;
  }

  @Override
  public boolean isAllowedPreceedingSemicolon() {
    return false;
  }
  
  @Override
  public boolean isEnvironmentTable(String upvalue) {
    return false;
  }
  
}

class Version51 extends Version {
  
  Version51() {
    super(0x51);
  }
  
  @Override
  public LHeaderType getLHeaderType() {
    return LHeaderType.TYPE51;
  }
  
  @Override
  public int getOuterBlockScopeAdjustment() {
    return -1;
  }
  
  @Override
  public boolean usesOldLoadNilEncoding() {
    return true;
  }
  
  @Override
  public boolean usesInlineUpvalueDeclarations() {
    return true;
  }
  
  @Override
  public Op getTForTarget() {
    return Op.TFORLOOP;
  }
  
  @Override
  public Op getForTarget() {
    return null;
  }

  @Override
  public boolean isBreakableLoopEnd(Op op) {
    return op == Op.JMP || op == Op.FORLOOP;
  }
  
  @Override
  public boolean isAllowedPreceedingSemicolon() {
    return false;
  }
  
  @Override
  public boolean isEnvironmentTable(String upvalue) {
    return false;
  }
  
}

class Version52 extends Version {
  
  Version52() {
    super(0x52);
  }
  
  @Override
  public LHeaderType getLHeaderType() {
    return LHeaderType.TYPE52;
  }
  
  @Override
  public int getOuterBlockScopeAdjustment() {
    return 0;
  }
  
  @Override
  public boolean usesOldLoadNilEncoding() {
    return false;
  }
  
  @Override
  public boolean usesInlineUpvalueDeclarations() {
    return false;
  }

  @Override
  public Op getTForTarget() {
    return Op.TFORCALL;
  }

  @Override
  public Op getForTarget() {
    return null;
  }

  @Override
  public boolean isBreakableLoopEnd(Op op) {
    return op == Op.JMP || op == Op.FORLOOP || op == Op.TFORLOOP;
  }
  
  @Override
  public boolean isAllowedPreceedingSemicolon() {
    return true;
  }
  
  @Override
  public boolean isEnvironmentTable(String name) {
    return name.equals("_ENV");
  }
  
}

class Version53 extends Version {
  
  Version53() {
    super(0x53);
  }
  
  @Override
  public LHeaderType getLHeaderType() {
    return LHeaderType.TYPE53;
  }
  
  @Override
  public int getOuterBlockScopeAdjustment() {
    return 0;
  }
  
  @Override
  public boolean usesOldLoadNilEncoding() {
    return false;
  }
  
  @Override
  public boolean usesInlineUpvalueDeclarations() {
    return false;
  }

  @Override
  public Op getTForTarget() {
    return Op.TFORCALL;
  }

  @Override
  public Op getForTarget() {
    return null;
  }

  @Override
  public boolean isBreakableLoopEnd(Op op) {
    return op == Op.JMP || op == Op.FORLOOP || op == Op.TFORLOOP;
  }
  
  @Override
  public boolean isAllowedPreceedingSemicolon() {
    return true;
  }
  
  @Override
  public boolean isEnvironmentTable(String name) {
    return name.equals("_ENV");
  }
  
}


class Version54 extends Version {
  
  Version54() {
    super(0x54);
  }
  
  @Override
  public LHeaderType getLHeaderType() {
    return LHeaderType.TYPE54;
  }
  
  @Override
  public int getOuterBlockScopeAdjustment() {
    return 0;
  }
  
  @Override
  public boolean usesOldLoadNilEncoding() {
    return false;
  }
  
  @Override
  public boolean usesInlineUpvalueDeclarations() {
    return false;
  }

  @Override
  public Op getTForTarget() {
    return Op.TFORCALL;
  }

  @Override
  public Op getForTarget() {
    return null;
  }

  @Override
  public boolean isBreakableLoopEnd(Op op) {
    return op == Op.JMP || op == Op.FORLOOP || op == Op.TFORLOOP;
  }
  
  @Override
  public boolean isAllowedPreceedingSemicolon() {
    return true;
  }
  
  @Override
  public boolean isEnvironmentTable(String name) {
    return name.equals("_ENV");
  }
  
}
