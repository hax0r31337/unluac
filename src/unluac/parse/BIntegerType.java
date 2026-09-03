package unluac.parse;

import java.math.BigInteger;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class BIntegerType extends BObjectType<BInteger> {

  public final int intSize;
  /**
   * Lua 5.4 dumps every "int" and "size_t" as a variable-length quantity:
   * big-endian groups of 7 bits, the final byte flagged by 0x80 (see
   * dumpSize in ldump.c). When set, {@link #intSize} is meaningless.
   */
  public final boolean varint;
  
  public BIntegerType(int intSize) {
    this.intSize = intSize;
    this.varint = false;
  }
  
  private BIntegerType(boolean varint) {
    this.intSize = 0;
    this.varint = varint;
  }
  
  /** The Lua 5.4 variable-length integer encoding. */
  public static BIntegerType getVarintType() {
    return new BIntegerType(true);
  }
  
  private static BInteger parse_varint(ByteBuffer buffer) {
    long value = 0;
    int count = 0;
    int b;
    do {
      b = 0xFF & buffer.get();
      value = (value << 7) | (b & 0x7F);
      if(++count > 9) {
        throw new IllegalStateException("The input chunk contains a variable-length integer that is too long.");
      }
    } while((b & 0x80) == 0);
    if(value > Integer.MAX_VALUE || value < 0) {
      return new BInteger(BigInteger.valueOf(value));
    }
    return new BInteger((int) value);
  }
  
  protected BInteger raw_parse(ByteBuffer buffer, BHeader header) {
    BInteger value;
    if(varint) {
      return parse_varint(buffer);
    }
    switch(intSize) {
      case 0:
        value = new BInteger(0);
        break;
      case 1:
        value = new BInteger(buffer.get());
        break;
      case 2:
        value = new BInteger(buffer.getShort());
        break;
      case 4:
        value = new BInteger(buffer.getInt());
        break;
      default: {
        byte[] bytes = new byte[intSize];
        int start = 0;
        int delta = 1;
        if(buffer.order() == ByteOrder.LITTLE_ENDIAN) {
          start = intSize - 1;
          delta = -1;
        }
        for(int i = start; i >= 0 && i < intSize; i += delta) {
          bytes[i] = buffer.get();
        }
        value = new BInteger(new BigInteger(bytes));
      }
        
    }
    return value;
  }
  
  @Override
  public BInteger parse(ByteBuffer buffer, BHeader header) {
    BInteger value = raw_parse(buffer, header);
    if(header.debug){
      System.out.println("-- parsed <integer> " + value.asInt());
    }
    return value;
  }
  
}
