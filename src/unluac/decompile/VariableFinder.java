package unluac.decompile;

import java.util.ArrayList;
import java.util.List;

import unluac.parse.LFunction;
import unluac.parse.LUpvalue;

public class VariableFinder {

  static class RegisterState {
    
    public RegisterState() {
      temporary = false;
      local = false;
      read = false;
      written = false;
    }
    
    boolean temporary;
    boolean local;
    boolean read;
    boolean written;
  }
  
  static class RegisterStates {
    
    RegisterStates(int registers, int lines) {
      this.registers = registers;
      this.lines = lines;
      states = new RegisterState[lines][registers];
      for(int line = 0; line < lines; line++) {
        for(int register = 0; register < registers; register++) {
          states[line][register] = new RegisterState();
        }
      }
    }
    
    public RegisterState get(int register, int line) {
      return states[line - 1][register];
    }
    
    public void setLocal(int register, int line) {
      for(int r = 0; r <= register; r++) {
        get(r, line).local = true;
      }
    }
    
    public void setTemporary(int register, int line) {
      for(int r = register; r < registers; r++) {
        get(r, line).temporary = true;
      }
    }
    
    private int registers;
    private int lines;
    private RegisterState[][] states;
    
  }
  
  private static boolean isConstantReference(int value) {
    return (value & 0x100) != 0;
  }
  
  public static Declaration[] process(Decompiler d, int args, int registers) {
    Code code = d.code;
    RegisterStates states = new RegisterStates(registers, code.length());
    boolean[] skip = new boolean[code.length()];
    for(int line = 1; line <= code.length(); line++) {
      if(skip[line - 1]) continue;
      switch(code.op(line)) {
        case MOVE:
          states.get(code.A(line), line).written = true;
          states.get(code.B(line), line).read = true;
          states.setLocal(Math.min(code.A(line), code.B(line)), line);
          break;
        case LOADK:
        case LOADBOOL:
        case GETUPVAL:
        case GETGLOBAL:
        case NEWTABLE:
        case NEWTABLE50:
          states.get(code.A(line), line).written = true;
          break;
        case LOADNIL:
          for(int register = code.A(line); register <= code.B(line); register++) {
            states.get(register, line).written = true;
          }
          break;
        case GETTABLE:
          states.get(code.A(line), line).written = true;
          if(!isConstantReference(code.B(line))) states.get(code.B(line), line).read = true;
          if(!isConstantReference(code.C(line))) states.get(code.C(line), line).read = true;
          break;
        case SETGLOBAL:
        case SETUPVAL:
          states.get(code.A(line), line).read = true;
          break;
        case SETTABLE:
        case ADD:
        case SUB:
        case MUL:
        case DIV:
        case MOD:
        case POW:
          states.get(code.A(line), line).read = true;
          if(!isConstantReference(code.B(line))) states.get(code.B(line), line).read = true;
          if(!isConstantReference(code.C(line))) states.get(code.C(line), line).read = true;
          break;
        case SELF:
          states.get(code.A(line), line).written = true;
          states.get(code.A(line) + 1, line).written = true;
          states.get(code.B(line), line).read = true;
          if(!isConstantReference(code.C(line))) states.get(code.C(line), line).read = true;
          break;
        case UNM:
        case NOT:
        case LEN:
          states.get(code.A(line), line).written = true;
          states.get(code.B(line), line).read = true;
          break;
        case CONCAT:
          states.get(code.A(line), line).written = true;
          for(int register = code.B(line); register <= code.C(line); register++) {
            states.get(register, line).read = true;
            states.setTemporary(register, line);
          }
          break;
        case SETLIST:
          states.setTemporary(code.A(line) + 1, line);
          break;
        case JMP:
          break;
        case EQ:
        case LT:
        case LE:
          if(!isConstantReference(code.B(line))) states.get(code.B(line), line).read = true;
          if(!isConstantReference(code.C(line))) states.get(code.C(line), line).read = true;
          break;
        case TEST:
          states.get(code.A(line), line).read = true;
          break;
        case TESTSET:
          states.get(code.A(line), line).written = true;
          states.get(code.B(line), line).read = true;
          break;
        case CLOSURE: {
          LFunction f = d.function.functions[code.Bx(line)];
          for(LUpvalue upvalue : f.upvalues) {
            if(upvalue.instack) {
              states.setLocal(upvalue.idx, line);
            }
          }
          break;
        }
        case CALL:
        case TAILCALL: {
          int B = code.B(line);
          int C = code.C(line);
          if(code.op(line) != Op.TAILCALL) {
            if(C >= 2) {
              for(int register = code.A(line); register <= code.A(line) + C - 2; register++) {
                states.get(register, line).written = true;
              }
            }
          }
          for(int register = code.A(line); register <= code.A(line) + B - 1; register++) {
            states.get(code.A(line), line).read = true;
            states.setTemporary(code.A(line), line);
          }
          if(C >= 2) {
            int nline = line + 1;
            int register = code.A(line) + C - 2;
            while(register >= code.A(line) && nline <= code.length()) {
              if(code.op(nline) == Op.MOVE && code.B(nline) == register) {
                states.get(code.A(nline), nline).written = true;
                states.get(code.B(nline), nline).read = true;
                states.setLocal(code.A(nline), nline);
                skip[nline - 1] = true;
              }
              register--;
              nline++;
            }
          }
          break;
        }
      }
    }
    boolean deadVariables = d.getConfiguration().deadVariables;
    boolean[] unpromotable = deadVariables ? findUnpromotable(code, registers) : null;
    List<Declaration> declList = new ArrayList<Declaration>(registers);
    for(int register = 0; register < registers; register++) {
      String id = "L";
      boolean local = false;
      boolean temporary = false;
      int read = 0;
      int written = 0;
      if(register < args) {
        local = true;
        id = "A";
      }
      if(!local) {
        for(int line = 1; line <= code.length(); line++) {
          RegisterState state = states.get(register, line);
          if(state.local) local = true;
          if(state.temporary) temporary = true;
          if(state.read) read++;
          if(state.written) written++;
        }
      }
      if(!local && !temporary) {
        if(read >= 2 || read == 0) {
          local = true;
        }
      }
      if(!local && deadVariables && written > 0 && read >= 1 && !unpromotable[register]) {
        // A register that is written and then read exactly once would normally
        // be inlined into the single expression that consumes it. When
        // dead-variable output is requested, promote it to a named local
        // instead -- as long as it isn't bound by multi-value contiguity
        // (call/concat/setlist/vararg operands) -- so the computation becomes
        // its own readable assignment statement.
        local = true;
      }
      if(local) {
        Declaration decl = new Declaration(id + register + "_" + lc, 0, code.length() + d.getVersion().getOuterBlockScopeAdjustment());
        decl.register = register;
        lc++;
        declList.add(decl);
      }
    }
    //DEBUG
    /*
    for(Declaration decl : declList) {
      System.out.println("decl: " + decl.name + " " + decl.begin + " " + decl.end);
    }*/
    return declList.toArray(new Declaration[declList.size()]);
  }
  
  /**
   * Identifies registers that must remain inlined temporaries even in
   * dead-variable mode, because turning them into named locals would break
   * the multi-value contiguity that the bytecode relies on. These are the
   * operand/scratch slots of operations whose register layout is positional:
   * concatenation runs, table-constructor fills, call argument lists, and any
   * open-ended (multi-value) call/return/vararg. Single scalar results of a
   * fixed-arity call are intentionally left promotable.
   */
  private static boolean[] findUnpromotable(Code code, int registers) {
    boolean[] unpromotable = new boolean[registers];
    for(int line = 1; line <= code.length(); line++) {
      int A = code.A(line);
      switch(code.op(line)) {
        case CONCAT:
          // a .. b .. c reads a contiguous run of registers B..C
          for(int r = code.B(line); r <= code.C(line) && r < registers; r++) {
            unpromotable[r] = true;
          }
          break;
        case SETLIST:
        case SETLIST50:
        case SETLISTO:
          // Source values sit in the registers above the table register.
          for(int r = A + 1; r < registers; r++) {
            unpromotable[r] = true;
          }
          break;
        case SELF:
          // The method and the implicit self argument are call scratch.
          if(A < registers) unpromotable[A] = true;
          if(A + 1 < registers) unpromotable[A + 1] = true;
          break;
        case CALL:
        case TAILCALL: {
          int B = code.B(line);
          int C = code.C(line);
          // Argument registers (and an open argument list) are positional.
          if(B == 0) {
            for(int r = A; r < registers; r++) unpromotable[r] = true;
          } else {
            for(int r = A + 1; r <= A + B - 1 && r < registers; r++) {
              unpromotable[r] = true;
            }
          }
          // The function base doubles as the result slot. Only a single,
          // fixed result (C == 2) leaves a clean scalar worth naming; an
          // open or multiple result run must stay a temporary.
          if(code.op(line) == Op.TAILCALL || C != 2) {
            int last = (C == 0) ? registers - 1 : A + Math.max(C - 2, 0);
            for(int r = A; r <= last && r < registers; r++) {
              unpromotable[r] = true;
            }
          }
          break;
        }
        case RETURN: {
          int B = code.B(line);
          // Returned values are read positionally; keep them inlined.
          if(B == 0) {
            for(int r = A; r < registers; r++) unpromotable[r] = true;
          } else {
            for(int r = A; r <= A + B - 2 && r < registers; r++) {
              unpromotable[r] = true;
            }
          }
          break;
        }
        case VARARG: {
          int B = code.B(line);
          int last = (B == 0) ? registers - 1 : A + B - 2;
          for(int r = A; r <= last && r < registers; r++) {
            unpromotable[r] = true;
          }
          break;
        }
        default:
          break;
      }
    }
    return unpromotable;
  }

  static int lc = 0;

  private VariableFinder() {}
  
}
