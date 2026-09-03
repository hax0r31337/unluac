package unluac.decompile;

public enum OpcodeFormat {
  NONE,
  A,
  A_B,
  A_C,
  A_B_C,
  A_Bx,
  A_sBx,
  Ax,
  sBx,
  // Lua 5.4 layouts
  A_k,
  A_B_k,
  A_sB_k,
  A_B_sC,
  A_B_C_k,
  A_sB_C_k,
  sJ;
}
