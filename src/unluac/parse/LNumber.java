package unluac.parse;

import unluac.parse.LNumberType.NumberMode;

public abstract class LNumber extends LObject {

  public static LNumber makeInteger(int number) {
    return new LIntNumber(number);
  }
  
  /** A Lua 5.3/5.4 float-subtype number (prints with a decimal point). */
  public static LNumber makeFloat(double number) {
    return new LDoubleNumber(number, LNumberType.NumberMode.MODE_FLOAT);
  }
  
  @Override
  public abstract String toString();
    
  //TODO: problem solution for this issue
  public abstract double value();
  
  /**
   * Whether this is a float-subtype number of Lua 5.3+ (as opposed to an
   * integer, or a 5.0-5.2 number with no subtype). An integral-valued float
   * must keep printing as a float, so callers deciding "is this an integer"
   * must consult this as well as {@link #value()}.
   */
  public boolean isFloat() {
    return false;
  }
  
  /**
   * Source text for a float that parses back to exactly the same value: Java's
   * shortest round-trip form for finite values (Lua's lexer accepts the
   * exponent notation), and expressions for the values that have no literal.
   */
  static String formatFloat(double number) {
    if(Double.isNaN(number)) {
      return "(0/0)";
    } else if(Double.isInfinite(number)) {
      return number > 0 ? "1e9999" : "-1e9999";
    } else {
      return Double.toString(number);
    }
  }
  
  /**
   * Source text for a 64-bit integer. {@code math.mininteger} has no decimal
   * literal (its negation overflows to a float), so it is written in hex,
   * which Lua wraps around to the integer.
   */
  static String formatInteger(long number) {
    if(number == Long.MIN_VALUE) {
      return "0x8000000000000000";
    }
    return Long.toString(number);
  }
}

class LFloatNumber extends LNumber {
  
  public final float number;
  public final LNumberType.NumberMode mode;
  
  public LFloatNumber(float number, LNumberType.NumberMode mode) {
    this.number = number;
    this.mode = mode;
  }
  
  @Override
  public String toString() {
    if(mode == LNumberType.NumberMode.MODE_NUMBER && number == (float) Math.round(number)) {
      return Integer.toString((int) number);
    } else {
      return formatFloat(number);
    }
  }
  
  @Override
  public boolean isFloat() {
    return mode == LNumberType.NumberMode.MODE_FLOAT;
  }
  
  @Override
  public boolean equals(Object o) {
    if(o instanceof LFloatNumber) {
      return number == ((LFloatNumber) o).number;
    } else if(o instanceof LNumber) {
      return value() == ((LNumber) o).value();
    }
    return false;
  }
  
  @Override
  public double value() {
    return number;
  }
  
}

class LDoubleNumber extends LNumber {
  
  public final double number;
  public final LNumberType.NumberMode mode;
  
  public LDoubleNumber(double number, LNumberType.NumberMode mode) {
    this.number = number;
    this.mode = mode;
  }
  
  @Override
  public String toString() {
    if(mode == LNumberType.NumberMode.MODE_NUMBER && number == (double) Math.round(number)) {
      return Long.toString((long) number);
    } else {
      return formatFloat(number);
    }
  }
  
  @Override
  public boolean isFloat() {
    return mode == LNumberType.NumberMode.MODE_FLOAT;
  }
  
  @Override
  public boolean equals(Object o) {
    if(o instanceof LDoubleNumber) {
      return number == ((LDoubleNumber) o).number;
    } else if(o instanceof LNumber) {
      return value() == ((LNumber) o).value();
    }
    return false;
  }
  
  @Override
  public double value() {
    return number;
  }
  
}

class LIntNumber extends LNumber {
  
  public final int number;
  
  public LIntNumber(int number) {
    this.number = number;
  }
  
  @Override
  public String toString() {    
    return Integer.toString(number);
  }
  
  @Override
  public boolean equals(Object o) {
    if(o instanceof LIntNumber) {
      return number == ((LIntNumber) o).number;
    } else if(o instanceof LNumber) {
      return value() == ((LNumber) o).value();
    }
    return false;
  }
  
  @Override
  public double value() {
    return number;
  }
  
}

class LLongNumber extends LNumber {
  
  public final long number;
  
  public LLongNumber(long number) {
    this.number = number;
  }
  
  @Override
  public String toString() {    
    return formatInteger(number);
  }
  
  @Override
  public boolean equals(Object o) {
    if(o instanceof LLongNumber) {
      return number == ((LLongNumber) o).number;
    } else if(o instanceof LNumber) {
      return value() == ((LNumber) o).value();
    }
    return false;
  }
  
  @Override
  public double value() {
    return number;
  }
  
}