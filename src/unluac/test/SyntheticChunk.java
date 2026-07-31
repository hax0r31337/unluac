package unluac.test;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Assembles a minimal Lua 5.1 binary chunk from raw instructions, so unit
 * tests can exercise bytecode analysis on synthetic code without invoking
 * luac. Only what the tests need is supported: no constants, no debug info
 * (the resulting functions parse as stripped), 4-byte ints and size_t,
 * 8-byte doubles, little endian.
 */
public class SyntheticChunk {

  public static class Func {
    public int numParams = 0;
    public int numUpvalues = 0;
    public int isVararg = 0;
    public int maxStack = 10;
    public final List<Integer> code = new ArrayList<Integer>();
    public final List<Func> children = new ArrayList<Func>();

    public Func add(int codepoint) {
      code.add(codepoint);
      return this;
    }
  }

  // Lua 5.1 opcode numbers (see OpcodeMap).
  public static final int MOVE = 0, LOADK = 1, LOADBOOL = 2, LOADNIL = 3,
      GETUPVAL = 4, GETGLOBAL = 5, GETTABLE = 6, SETGLOBAL = 7, SETUPVAL = 8,
      SETTABLE = 9, NEWTABLE = 10, SELF = 11, ADD = 12, SUB = 13, MUL = 14,
      DIV = 15, MOD = 16, POW = 17, UNM = 18, NOT = 19, LEN = 20, CONCAT = 21,
      JMP = 22, EQ = 23, LT = 24, LE = 25, TEST = 26, TESTSET = 27, CALL = 28,
      TAILCALL = 29, RETURN = 30, FORLOOP = 31, FORPREP = 32, TFORLOOP = 33,
      SETLIST = 34, CLOSE = 35, CLOSURE = 36, VARARG = 37;

  public static int iABC(int op, int a, int b, int c) {
    return op | a << 6 | c << 14 | b << 23;
  }

  public static int iABx(int op, int a, int bx) {
    return op | a << 6 | bx << 14;
  }

  public static int iAsBx(int op, int a, int sbx) {
    return iABx(op, a, sbx + 131071);
  }

  public static byte[] assemble(Func main) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    // Header: signature, version 5.1, format 0, little endian, int 4,
    // size_t 4, instruction 4, number 8, number is floating point.
    byte[] header = {0x1B, 0x4C, 0x75, 0x61, 0x51, 0x00, 0x01, 0x04, 0x04, 0x04, 0x08, 0x00};
    out.write(header, 0, header.length);
    main.isVararg = 2;
    writeFunction(out, main);
    return out.toByteArray();
  }

  private static void writeFunction(ByteArrayOutputStream out, Func f) {
    writeInt(out, 0); // source name: empty string (size_t 0)
    writeInt(out, 0); // linedefined
    writeInt(out, 0); // lastlinedefined
    out.write(f.numUpvalues);
    out.write(f.numParams);
    out.write(f.isVararg);
    out.write(f.maxStack);
    writeInt(out, f.code.size());
    for(int codepoint : f.code) {
      writeInt(out, codepoint);
    }
    writeInt(out, 0); // constants
    writeInt(out, f.children.size());
    for(Func child : f.children) {
      writeFunction(out, child);
    }
    writeInt(out, 0); // source line positions
    writeInt(out, 0); // locals
    writeInt(out, 0); // upvalue names
  }

  private static void writeInt(ByteArrayOutputStream out, int value) {
    out.write(value & 0xFF);
    out.write((value >>> 8) & 0xFF);
    out.write((value >>> 16) & 0xFF);
    out.write((value >>> 24) & 0xFF);
  }

  private SyntheticChunk() {}

}
