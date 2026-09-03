package unluac.parse;

import java.nio.ByteBuffer;

public class LUpvalueType extends BObjectType<LUpvalue> {

  public static LUpvalueType getType54() {
    return new LUpvalueType54();
  }


  @Override
  public LUpvalue parse(ByteBuffer buffer, BHeader header) {
    LUpvalue upvalue = new LUpvalue();
    upvalue.instack = buffer.get() != 0;
    upvalue.idx = 0xFF & buffer.get();
    return upvalue;
  }

}

class LUpvalueType54 extends LUpvalueType {

  @Override
  public LUpvalue parse(ByteBuffer buffer, BHeader header) {
    LUpvalue upvalue = super.parse(buffer, header);
    upvalue.kind = 0xFF & buffer.get();
    return upvalue;
  }

}