package unluac.decompile;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

import unluac.decompile.analysis.ControlFlowGraph;
import unluac.decompile.analysis.LifetimeAnalysis;
import unluac.decompile.analysis.LifetimeAnalysis.Chain;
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
    if(d.getConfiguration().chains) {
      return processChains(d, args, registers);
    }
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
    // Dead-variable expansion: single-use temporaries in stripped functions are
    // materialized as named locals instead of being inlined; the Optimizer then
    // folds the trivial ones back. Always on outside the test-only verbatim mode.
    boolean expandTemporaries = !d.getConfiguration().verbatim;
    boolean[] unpromotable = expandTemporaries ? findUnpromotable(code, registers) : null;
    // For each register, the line at which it holds a table-constructor element
    // -- a positional temporary consumed by SETLIST -- and how many distinct
    // table constructors it feeds. When such a register is afterwards reused as
    // a named local, the local's declaration must begin after this point so the
    // element inlines into the table literal instead of referencing the
    // not-yet-live local (the stripped-function "local t = {...}; local x = ..."
    // register-reuse case). Registers that feed more than one constructor are a
    // shared scratch slot (e.g. the trailing element of every row of a nested
    // matrix); their lifetimes are ambiguous, so they are left untouched.
    int[] lastElementLine = new int[registers];
    int[] elementUses = new int[registers];
    for(int line = 1; line <= code.length(); line++) {
      int A = code.A(line);
      switch(code.op(line)) {
        case SETLIST: {
          int B = code.B(line);
          if(B == 0) B = registers - A - 1;
          for(int r = A + 1; r <= A + B && r < registers; r++) {
            lastElementLine[r] = line;
            elementUses[r]++;
          }
          break;
        }
        case SETLIST50:
        case SETLISTO: {
          int n = code.Bx(line) % 32;
          for(int r = A + 1; r <= A + n + 1 && r < registers; r++) {
            lastElementLine[r] = line;
            elementUses[r]++;
          }
          break;
        }
        default:
          break;
      }
    }
    boolean oldLoadNil = d.getVersion().usesOldLoadNilEncoding();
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
      if(!local && expandTemporaries && written > 0 && read >= 1 && !unpromotable[register]) {
        // A register that is written and then read exactly once would normally
        // be inlined into the single expression that consumes it. Promote it to
        // a named local instead -- as long as it isn't bound by multi-value
        // contiguity (call/concat/setlist/vararg operands) -- so the
        // computation becomes its own readable assignment statement.
        local = true;
      }
      if(local) {
        Declaration decl = new Declaration(id + register + "_" + lc, 0, code.length() + d.getVersion().getOuterBlockScopeAdjustment());
        decl.register = register;
        // If this register served as a single table-constructor's element before
        // becoming a named local, start the local's lifetime at its first write
        // past that point so the element phase inlines.
        if(register >= args && elementUses[register] == 1) {
          int w = firstWriteAfter(code, oldLoadNil, registers, register, lastElementLine[register]);
          if(w > 0) decl.declareLine = w;
        }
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
   * Chain-based variable model (PLAN.md Phase 3): declarations are derived
   * from def-use chains with tight scopes instead of whole-function guesses.
   * Parameters keep whole-function declarations; each LOCAL chain becomes a
   * declaration at its first definition line; TEMP and LOOP chains emit
   * nothing (the inline machinery resp. the for-block machinery own them).
   */
  private static Declaration[] processChains(Decompiler d, int args, int registers) {
    Code code = d.code;
    LFunction function = d.function;
    ControlFlowGraph cfg = new ControlFlowGraph(function, code);
    List<Chain> chains = LifetimeAnalysis.analyze(function, code, cfg);
    int scopeEnd = code.length() + d.getVersion().getOuterBlockScopeAdjustment();
    int argRegister = (d.getVersion().usesImplicitArgRegister() && (function.vararg & 1) != 0) ? 1 : 0;
    int paramCount = args + argRegister;
    // Names use a counter local to this function, not the shared static one:
    // the text must be identical every time this same function is decompiled
    // (the round-trip fixpoint check compares decompile output byte-for-byte),
    // and Lua scoping is per-function so cross-function uniqueness is moot.
    int seq = 0;
    List<Declaration> declList = new ArrayList<Declaration>();
    for(int register = 0; register < paramCount && register < registers; register++) {
      String id = register < args ? "A" : "L";
      Declaration decl = new Declaration(id + register + "_" + seq++, 0, scopeEnd);
      decl.register = register;
      decl.registerFixed = true;
      declList.add(decl);
    }
    List<Chain> locals = new ArrayList<Chain>();
    for(Chain chain : chains) {
      if(chain.kind == Chain.LOCAL && chain.register >= paramCount) {
        locals.add(chain);
      }
    }
    Collections.sort(locals, new Comparator<Chain>() {
      @Override
      public int compare(Chain a, Chain b) {
        if(a.begin != b.begin) return a.begin - b.begin;
        return a.register - b.register;
      }
    });
    for(Chain chain : locals) {
      Declaration decl = new Declaration("L" + chain.register + "_" + seq++, chain.begin,
          chain.begin == 0 ? scopeEnd : chain.end);
      decl.register = chain.register;
      decl.registerFixed = true;
      decl.activityLimit = chain.begin == 0 ? -1 : chain.activityLimit;
      declList.add(decl);
    }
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
  /**
   * The first line strictly after {@code from} at which {@code register} is the
   * target of an assignment, or -1 if none. Loop opcodes are excluded: a write
   * by FORLOOP/FORPREP/TFORCALL is a loop variable, handled separately, not the
   * start of an ordinary local's lifetime.
   */
  private static int firstWriteAfter(Code code, boolean oldLoadNil, int registers, int register, int from) {
    for(int line = from + 1; line <= code.length(); line++) {
      if(writesRegister(code, oldLoadNil, registers, register, line)) {
        return line;
      }
    }
    return -1;
  }

  private static boolean writesRegister(Code code, boolean oldLoadNil, int registers, int register, int line) {
    int A = code.A(line);
    switch(code.op(line)) {
      case MOVE: case LOADK: case LOADKX: case LOADBOOL: case GETUPVAL:
      case GETGLOBAL: case GETTABLE: case GETTABUP: case NEWTABLE: case NEWTABLE50:
      case ADD: case SUB: case MUL: case DIV: case MOD: case POW: case IDIV:
      case BAND: case BOR: case BXOR: case SHL: case SHR: case BNOT:
      case UNM: case NOT: case LEN: case CONCAT: case CLOSURE:
      case TESTSET: case TEST50:
        return A == register;
      case SELF:
        return A == register || A + 1 == register;
      case LOADNIL: {
        int max = oldLoadNil ? code.B(line) : A + code.B(line);
        return register >= A && register <= max;
      }
      case CALL: {
        int C = code.C(line);
        if(C == 1) return false;
        int last = (C == 0) ? registers - 1 : A + C - 2;
        return register >= A && register <= last;
      }
      case VARARG: {
        int B = code.B(line);
        int last = (B == 0) ? registers - 1 : A + B - 2;
        return register >= A && register <= last;
      }
      default:
        return false;
    }
  }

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
