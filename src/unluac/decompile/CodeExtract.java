package unluac.decompile;

public interface CodeExtract {

  int extract_A(int codepoint);

  int extract_C(int codepoint);

  int extract_B(int codepoint);

  int extract_Bx(int codepoint);

  int extract_sBx(int codepoint);

  int extract_op(int codepoint);

  /** The Lua 5.4 k flag; absent (always 0) in earlier encodings. */
  default int extract_k(int codepoint) {
    return 0;
  }

  /** The wide argument of EXTRAARG: every bit above the opcode. */
  default int extract_Ax(int codepoint) {
    return codepoint >>> 6;
  }

  /** The Lua 5.4 signed jump offset; the same as sBx in earlier encodings. */
  default int extract_sJ(int codepoint) {
    return extract_sBx(codepoint);
  }

  /** Lua 5.4 signed B (B - 127); the plain B field in earlier encodings. */
  default int extract_sB(int codepoint) {
    return extract_B(codepoint);
  }

  /** Lua 5.4 signed C (C - 127); the plain C field in earlier encodings. */
  default int extract_sC(int codepoint) {
    return extract_C(codepoint);
  }
}
