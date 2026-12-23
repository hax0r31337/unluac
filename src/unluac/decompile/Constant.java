package unluac.decompile;

import java.util.HashSet;
import java.util.Set;

import unluac.parse.LBoolean;
import unluac.parse.LNil;
import unluac.parse.LNumber;
import unluac.parse.LObject;
import unluac.parse.LString;

public class Constant {

  private static final Set<String> reservedWords = new HashSet<String>();
  
  static {
    reservedWords.add("and");
    reservedWords.add("break");
    reservedWords.add("do");
    reservedWords.add("else");
    reservedWords.add("elseif");
    reservedWords.add("end");
    reservedWords.add("false");
    reservedWords.add("for");
    reservedWords.add("function");
    reservedWords.add("goto"); // from 5.2 on, but quoting it is always fine
    reservedWords.add("if");
    reservedWords.add("in");
    reservedWords.add("local");
    reservedWords.add("nil");
    reservedWords.add("not");
    reservedWords.add("or");
    reservedWords.add("repeat");
    reservedWords.add("return");
    reservedWords.add("then");
    reservedWords.add("true");
    reservedWords.add("until");
    reservedWords.add("while");
  }
  
  private final int type;
  
  private final boolean bool;
  private final LNumber number;
  private final String string;
  
  public Constant(int constant) {
    type = 2;
    bool = false;
    number = LNumber.makeInteger(constant);
    string = null;
  }
  
  public Constant(LObject constant) {
    if(constant instanceof LNil) {
      type = 0;
      bool = false;
      number = null;
      string = null;
    } else if(constant instanceof LBoolean) {
      type = 1;
      bool = constant == LBoolean.LTRUE;
      number = null;
      string = null;
    } else if(constant instanceof LNumber) {
      type = 2;
      bool = false;
      number = (LNumber) constant;
      string = null;
    } else if(constant instanceof LString) {
      type = 3;
      bool = false;
      number = null;
      string = ((LString) constant).deref();
    } else {
      throw new IllegalArgumentException("Illegal constant type: " + constant.toString());
    }
  }
  
  public void print(Decompiler d, Output out, boolean braced) {
    switch(type) {
      case 0:
        out.print("nil");
        break;
      case 1:
        out.print(bool ? "true" : "false");
        break;
      case 2:
        out.print(number.toString());
        break;
      case 3:
        int newlines = 0;
        int unprintable = 0;
        boolean rawstring = d.getConfiguration().rawstring;
        boolean escapeUnicode = d.getConfiguration().escapeUnicode;
        for(int i = 0; i < string.length(); i++) {
          char c = string.charAt(i);
          if(c == '\n') {
            newlines++;
          } else if((c <= 31 && c != '\t') || c >= 127) {
            unprintable++;
          }
        }
        if(unprintable == 0 /* && !string.contains("[[") */ && (newlines > 1 || (newlines == 1 && string.indexOf('\n') != string.length() - 1))) {
          int pipe = 0;
          
          // check if the string ends with a ] closing bracket: we need to use a level>=1 delimiter to prevent a boo-boo then as otherwise the level0 delimited
          // string would be wrong: example:
          //    [[abc]]]
          // as that would parse as 'abc' plus a dangling closing bracket past the ]] string sentinel!
          char lc = string.charAt(string.length() - 1);
          if (lc == ']') {
            pipe = 1;       
          }

          // now find LUA double-bracketed delimiters of increasing level (>= 0)
          String pipeString = "]]";
          while(string.indexOf(pipeString) >= 0) {
            pipe++;
            pipeString = "]";
            int i = pipe;
            while(i-- > 0) pipeString += "=";
            pipeString += "]";
          }
          if(braced) out.print("(");
          out.print("[");
          for(int i = 0; i < pipe; i++) out.print("=");
          out.print("[");
          int indent = out.getIndentationLevel();
          out.setIndentationLevel(0);
          out.println();
          out.print(string);
          out.print("]");
          for(int i = 0; i < pipe; i++) out.print("=");
          out.print("]");
          if(braced) out.print(")");
          out.setIndentationLevel(indent);
        } else {
          out.print("\"");
          for(int i = 0; i < string.length(); i++) {
            char c = string.charAt(i);
            if(c <= 31 || c >= 127) {
              if(c == 7) {
                out.print("\\a");
              } else if(c == 8) {
                out.print("\\b");
              } else if(c == 12) {
                out.print("\\f");
              } else if(c == 10) {
                out.print("\\n");
              } else if(c == 13) {
                out.print("\\r");
              } else if(c == 9) {
                out.print("\\t");
              } else if(c == 11) {
                out.print("\\v");
              } else if(!escapeUnicode && !rawstring && utf8Length(string, i) > 0) {
                // A well-formed UTF-8 sequence: emit the character itself so
                // that CJK and other non-ASCII text stays readable.
                int n = utf8Length(string, i);
                out.print(utf8Decode(string, i, n));
                i += n - 1;
              } else if(!rawstring || c <= 127) {
                String dec = Integer.toString(c);
                int len = dec.length();
                out.print("\\");
                while(len++ < 3) {
                  out.print("0");
                }
                out.print(dec);
              } else {
                out.print((byte)c);
              }
            } else if(c == 34) {
              out.print("\\\"");
            } else if(c == 92) {
              out.print("\\\\");
            } else {
              out.print(Character.toString(c));
            }
          }
          out.print("\"");
        }
        break;
      default:
        throw new IllegalStateException();
    }
  }
  
  /**
   * Length in bytes of the well-formed UTF-8 sequence starting at {@code i}, or
   * 0 if there is none. A Lua string is a byte string, held here one byte per
   * char, so this walks raw bytes rather than Java characters.
   *
   * <p>Validation is strict: continuation bytes must be 10xxxxxx, and the
   * ranges that would admit overlong encodings, UTF-16 surrogates or code
   * points above U+10FFFF are rejected. Anything that fails falls back to the
   * caller's decimal escaping, so a binary string can never be silently
   * mangled into text.
   */
  private static int utf8Length(String s, int i) {
    int b0 = s.charAt(i) & 0xFF;
    int n;
    if(b0 >= 0xC2 && b0 <= 0xDF) {
      n = 2;
    } else if(b0 >= 0xE0 && b0 <= 0xEF) {
      n = 3;
    } else if(b0 >= 0xF0 && b0 <= 0xF4) {
      n = 4;
    } else {
      return 0; // ASCII, a stray continuation byte, or 0xC0/0xC1/0xF5..0xFF
    }
    if(i + n > s.length()) return 0;
    for(int k = 1; k < n; k++) {
      int b = s.charAt(i + k) & 0xFF;
      if(b < 0x80 || b > 0xBF) return 0;
      if(b > 0xFF) return 0; // not a byte: this string is not a byte string
    }
    int b1 = s.charAt(i + 1) & 0xFF;
    if(b0 == 0xE0 && b1 < 0xA0) return 0; // overlong 3-byte
    if(b0 == 0xED && b1 > 0x9F) return 0; // UTF-16 surrogate half
    if(b0 == 0xF0 && b1 < 0x90) return 0; // overlong 4-byte
    if(b0 == 0xF4 && b1 > 0x8F) return 0; // beyond U+10FFFF
    return n;
  }

  /**
   * Decodes the {@code n}-byte UTF-8 sequence at {@code i}, which
   * {@link #utf8Length} has already validated.
   */
  private static String utf8Decode(String s, int i, int n) {
    int cp = s.charAt(i) & (0xFF >> (n + 1));
    for(int k = 1; k < n; k++) {
      cp = (cp << 6) | (s.charAt(i + k) & 0x3F);
    }
    return new String(Character.toChars(cp));
  }

  public boolean isNil() {
    return type == 0;
  }
  
  public boolean isBoolean() {
    return type == 1;
  }
  
  public boolean isNumber() {
    return type == 2;
  }
  
  public boolean isInteger() {
    return !number.isFloat() && number.value() == Math.round(number.value());
  }
  
  public int asInteger() {
    if(!isInteger()) {
      throw new IllegalStateException();
    }
    return (int) number.value();
  }
  
  public boolean isString() {
    return type == 3;
  }
  
  public boolean isIdentifier() {
    if(!isString()) {
      return false;
    }
    if(reservedWords.contains(string)) {
      return false;
    }
    if(string.length() == 0) {
      return false;
    }
    char start = string.charAt(0);
    if(start != '_' && !Character.isLetter(start)) {
      return false;
    }
    for(int i = 1; i < string.length(); i++) {
      char next = string.charAt(i);
      if(Character.isLetter(next)) {
        continue;
      }
      if(Character.isDigit(next)) {
        continue;
      }
      if(next == '_') {
        continue;
      }
      return false;
    }
    return true;
  }
  
  public String asName() {
    if(type != 3) {
      throw new IllegalStateException();
    }
    return string;
  }
  
}
