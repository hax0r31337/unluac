package unluac.test;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;

import unluac.Configuration;
import unluac.Version;
import unluac.decompile.Code;
import unluac.decompile.CodeExtract;
import unluac.parse.BHeader;
import unluac.parse.LFunction;
import unluac.parse.LLocal;
import unluac.parse.LObject;

public class Compare {

  /**
   * Determines if two files of lua bytecode are the same
   * (except possibly for line numbers, and for the register operand of the
   * implicit final return of a Lua 5.4 function, see {@link #code_equal}).
   */
  public static boolean bytecode_equal(String file1, String file2) {
    LFunction main1 = file_to_function(file1);
    LFunction main2 = file_to_function(file2);
    return function_equal(main1, main2);
  }

  /**
   * Instruction-for-instruction equality. Lua 5.4's implicit final
   * {@code RETURN A 1} (no values) carries the number of locals in scope in
   * A; it affects nothing at runtime, but verbatim decompilation of a
   * stripped function cannot recover how many of the trailing temporaries
   * were named locals, so that one operand is ignored.
   */
  private static boolean code_equal(LFunction f1, LFunction f2) {
    int length = f1.code.length;
    if(length != f2.code.length) {
      return false;
    }
    for(int i = 0; i < length; i++) {
      int c1 = f1.code[i];
      int c2 = f2.code[i];
      if(c1 == c2) continue;
      if(i == length - 1 && f1.header.version == Version.LUA54 && isEmptyReturn54(c1) && isEmptyReturn54(c2)) {
        continue;
      }
      return false;
    }
    return true;
  }

  private static boolean isEmptyReturn54(int codepoint) {
    CodeExtract ex = Code.Code54;
    if(ex.extract_op(codepoint) != 70) return false; // OP_RETURN
    if(ex.extract_B(codepoint) != 1) return false; // no return values
    return true;
  }

  public static boolean function_equal(LFunction f1, LFunction f2) {
    if(f1.maximumStackSize != f2.maximumStackSize) {
      return false;
    }
    if(f1.numParams != f2.numParams) {
      return false;
    }
    if(f1.numUpvalues != f2.numUpvalues) {
      return false;
    }
    if(f1.vararg != f2.vararg) {
      return false;
    }
    if(!code_equal(f1, f2)) {
      return false;
    }
    if(f1.constants.length != f2.constants.length) {
      return false;
    }
    for(int i = 0; i < f1.constants.length; i++) {
      if(!object_equal(f1.constants[i], f2.constants[i])) {
        return false;
      }
    }
    if(f1.locals.length != f2.locals.length) {
      return false;
    }
    for(int i = 0; i < f1.locals.length; i++) {
      if(!local_equal(f1.locals[i], f2.locals[i])) {
        return false;
      }
    }
    if(f1.upvalues.length != f2.upvalues.length) {
      return false;
    }
    for(int i = 0; i < f1.upvalues.length; i++) {
      if(!f1.upvalues[i].equals(f2.upvalues[i])) {
        return false;
      }
    }
    if(f1.functions.length != f2.functions.length) {
      return false;
    }
    for(int i = 0; i < f1.functions.length; i++) {
      if(!function_equal(f1.functions[i], f2.functions[i])) {
        return false;
      }
    }
    return true;
  }
  
  public static boolean object_equal(LObject o1, LObject o2) {
    return o1.equals(o2);
  }
  
  public static boolean local_equal(LLocal l1, LLocal l2) {
    if(l1.start != l2.start) {
      return false;
    }
    if(l1.end != l2.end) {
      return false;
    }
    if(!l1.name.equals(l2.name)) {
      return false;
    }
    return true;
  }
  
  public static LFunction file_to_function(String filename) {
    try {
      RandomAccessFile file = new RandomAccessFile(filename, "r");
      ByteBuffer buffer = ByteBuffer.allocate((int) file.length());
      buffer.order(ByteOrder.LITTLE_ENDIAN);
      int len = (int) file.length();
      FileChannel in = file.getChannel();
      while(len > 0) len -= in.read(buffer);
      buffer.rewind();
      BHeader header = new BHeader(buffer, new Configuration());
      return header.main;
    } catch(IOException e) {
      return null;
    }
  }
  
}
