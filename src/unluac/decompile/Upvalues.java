package unluac.decompile;

import java.util.HashSet;
import java.util.Set;

import unluac.decompile.expression.UpvalueExpression;
import unluac.parse.LFunction;
import unluac.parse.LUpvalue;

public class Upvalues {

  private final LUpvalue[] upvalues;
  
  public Upvalues(LFunction func, Declaration[] parentDecls, int line) {
    this.upvalues = func.upvalues;
    for(LUpvalue upvalue : upvalues) {
      if(upvalue.name == null || upvalue.name.isEmpty()) {
        if(upvalue.instack) {
          if(parentDecls != null) {
            for(Declaration decl : parentDecls) {
              if(decl.register == upvalue.idx && decl.isActive(line)) {
                upvalue.name = decl.name;
                // The capture can be the last use of an inferred variable, but
                // one that continues after it takes precedence.
                if(line < decl.end) break;
              }
            }
          }
        } else {
          LUpvalue[] parentvals = func.parent.upvalues;
          if(upvalue.idx >= 0 && upvalue.idx < parentvals.length) {
            upvalue.name = parentvals[upvalue.idx].name;
          }
        }
      }
    }
  }
  
  public String getName(int index) {
    if(index < upvalues.length && upvalues[index].name != null && !upvalues[index].name.isEmpty()) {
      return upvalues[index].name;
    } else {
      //TODO: SET ERROR
      return "_UPVALUE" + index + "_";
    }
  }
  
  public Set<String> getNames() {
    Set<String> names = new HashSet<String>();
    for(int i = 0; i < upvalues.length; i++) {
      names.add(getName(i));
    }
    return names;
  }

  public UpvalueExpression getExpression(int index) {
    return new UpvalueExpression(getName(index));
  }
  
}
