package unluac.parse;

public class LUpvalue extends BObject {

  public boolean instack;
  public int idx;
  /** Lua 5.4 variable kind (0 regular, 1 const, 2 to-be-closed, 3 compile-time constant). */
  public int kind;
  
  public String name;
  
  public boolean equals(Object obj) {
    if(obj instanceof LUpvalue) {
      LUpvalue upvalue = (LUpvalue) obj;
      if(!(instack == upvalue.instack && idx == upvalue.idx)) {
        return false;
      }
      if(name == upvalue.name) {
        return true;
      }
      return name != null && name.equals(upvalue.name);
    } else {
      return false;
    }
  }
  
}
