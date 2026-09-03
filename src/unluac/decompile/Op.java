package unluac.decompile;

public enum Op {
  // Lua 5.1 Opcodes
  MOVE(OpcodeFormat.A_B),
  LOADK(OpcodeFormat.A_Bx),
  LOADBOOL(OpcodeFormat.A_B_C),
  LOADNIL(OpcodeFormat.A_B),
  GETUPVAL(OpcodeFormat.A_B),
  GETGLOBAL(OpcodeFormat.A_Bx),
  GETTABLE(OpcodeFormat.A_B_C),
  SETGLOBAL(OpcodeFormat.A_Bx),
  SETUPVAL(OpcodeFormat.A_B),
  SETTABLE(OpcodeFormat.A_B_C),
  NEWTABLE(OpcodeFormat.A_B_C),
  SELF(OpcodeFormat.A_B_C),
  ADD(OpcodeFormat.A_B_C),
  SUB(OpcodeFormat.A_B_C),
  MUL(OpcodeFormat.A_B_C),
  DIV(OpcodeFormat.A_B_C),
  MOD(OpcodeFormat.A_B_C),
  POW(OpcodeFormat.A_B_C),
  UNM(OpcodeFormat.A_B),
  NOT(OpcodeFormat.A_B),
  LEN(OpcodeFormat.A_B),
  CONCAT(OpcodeFormat.A_B_C),
  JMP(OpcodeFormat.sBx), // Different in 5.2
  EQ(OpcodeFormat.A_B_C),
  LT(OpcodeFormat.A_B_C),
  LE(OpcodeFormat.A_B_C),
  TEST(OpcodeFormat.A_C),
  TESTSET(OpcodeFormat.A_B_C),
  CALL(OpcodeFormat.A_B_C),
  TAILCALL(OpcodeFormat.A_B_C),
  RETURN(OpcodeFormat.A_B),
  FORLOOP(OpcodeFormat.A_sBx),
  FORPREP(OpcodeFormat.A_sBx),
  TFORLOOP(OpcodeFormat.A_C),
  SETLIST(OpcodeFormat.A_B_C),
  CLOSE(OpcodeFormat.A),
  CLOSURE(OpcodeFormat.A_Bx),
  VARARG(OpcodeFormat.A_B),
  // Lua 5.2 Opcodes
  LOADKX(OpcodeFormat.A),
  GETTABUP(OpcodeFormat.A_B_C),
  SETTABUP(OpcodeFormat.A_B_C),
  TFORCALL(OpcodeFormat.A_C),
  EXTRAARG(OpcodeFormat.Ax),
  // Lua 5.0 Opcodes
  NEWTABLE50(OpcodeFormat.A_B_C),
  SETLIST50(OpcodeFormat.A_B_C),
  SETLISTO(OpcodeFormat.A_Bx),
  TFORPREP(OpcodeFormat.A_sBx),
  TEST50(OpcodeFormat.A_B_C),
  // Lua 5.3 Opcodes
  IDIV(OpcodeFormat.A_B_C),
  BAND(OpcodeFormat.A_B_C),
  BOR(OpcodeFormat.A_B_C),
  BXOR(OpcodeFormat.A_B_C),
  SHL(OpcodeFormat.A_B_C),
  SHR(OpcodeFormat.A_B_C),
  BNOT(OpcodeFormat.A_B),
  // Lua 5.4 Opcodes
  LOADI(OpcodeFormat.A_sBx),
  LOADF(OpcodeFormat.A_sBx),
  LOADFALSE(OpcodeFormat.A),
  LFALSESKIP(OpcodeFormat.A),
  LOADTRUE(OpcodeFormat.A),
  GETI(OpcodeFormat.A_B_C),
  GETFIELD(OpcodeFormat.A_B_C),
  SETI(OpcodeFormat.A_B_C_k),
  SETFIELD(OpcodeFormat.A_B_C_k),
  ADDI(OpcodeFormat.A_B_sC),
  ADDK(OpcodeFormat.A_B_C),
  SUBK(OpcodeFormat.A_B_C),
  MULK(OpcodeFormat.A_B_C),
  MODK(OpcodeFormat.A_B_C),
  POWK(OpcodeFormat.A_B_C),
  DIVK(OpcodeFormat.A_B_C),
  IDIVK(OpcodeFormat.A_B_C),
  BANDK(OpcodeFormat.A_B_C),
  BORK(OpcodeFormat.A_B_C),
  BXORK(OpcodeFormat.A_B_C),
  SHRI(OpcodeFormat.A_B_sC),
  SHLI(OpcodeFormat.A_B_sC),
  MMBIN(OpcodeFormat.A_B_C),
  MMBINI(OpcodeFormat.A_sB_C_k),
  MMBINK(OpcodeFormat.A_B_C_k),
  TBC(OpcodeFormat.A),
  EQK(OpcodeFormat.A_B_k),
  EQI(OpcodeFormat.A_sB_k),
  LTI(OpcodeFormat.A_sB_k),
  LEI(OpcodeFormat.A_sB_k),
  GTI(OpcodeFormat.A_sB_k),
  GEI(OpcodeFormat.A_sB_k),
  RETURN0(OpcodeFormat.NONE),
  RETURN1(OpcodeFormat.A),
  VARARGPREP(OpcodeFormat.A);
  
  private final OpcodeFormat format;
  
  private Op(OpcodeFormat format) {
    this.format = format;
  }
  
  public String codePointToString(int codepoint, CodeExtract ex) {
    switch(format) {
      case A:
        return this.name() + " " + ex.extract_A(codepoint);
      case A_B:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_B(codepoint);
      case A_C:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_C(codepoint);
      case A_B_C:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_B(codepoint) + " " + ex.extract_C(codepoint);
      case A_Bx:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_Bx(codepoint);
      case A_sBx:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_sBx(codepoint);
      case Ax:
        return this.name() + " <Ax>"; 
      case sBx:
        return this.name() + " " + ex.extract_sBx(codepoint);
      case A_k:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_k(codepoint);
      case A_B_k:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_B(codepoint) + " " + ex.extract_k(codepoint);
      case A_sB_k:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_sB(codepoint) + " " + ex.extract_k(codepoint);
      case A_B_sC:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_B(codepoint) + " " + ex.extract_sC(codepoint);
      case A_B_C_k:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_B(codepoint) + " " + ex.extract_C(codepoint) + " " + ex.extract_k(codepoint);
      case A_sB_C_k:
        return this.name() + " " + ex.extract_A(codepoint) + " " + ex.extract_sB(codepoint) + " " + ex.extract_C(codepoint) + " " + ex.extract_k(codepoint);
      case sJ:
        return this.name() + " " + ex.extract_sJ(codepoint);
      default:
        return this.name();
    }
  }
}
