package unluac.decompile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;
import java.util.ListIterator;

import unluac.Configuration;
import unluac.Version;
import unluac.decompile.block.AlwaysLoop;
import unluac.decompile.block.Block;
import unluac.decompile.block.BooleanIndicator;
import unluac.decompile.block.Break;
import unluac.decompile.block.CompareBlock;
import unluac.decompile.block.DoEndBlock;
import unluac.decompile.block.ElseEndBlock;
import unluac.decompile.block.ForBlock;
import unluac.decompile.block.IfThenElseBlock;
import unluac.decompile.block.IfThenEndBlock;
import unluac.decompile.block.OuterBlock;
import unluac.decompile.block.RepeatBlock;
import unluac.decompile.block.SetBlock;
import unluac.decompile.block.TForBlock;
import unluac.decompile.block.WhileBlock;
import unluac.decompile.branch.AndBranch;
import unluac.decompile.branch.AssignNode;
import unluac.decompile.branch.Branch;
import unluac.decompile.branch.CompareKNode;
import unluac.decompile.branch.EQNode;
import unluac.decompile.branch.LENode;
import unluac.decompile.branch.LTNode;
import unluac.decompile.branch.OrBranch;
import unluac.decompile.branch.TestNode;
import unluac.decompile.branch.TestSetNode;
import unluac.decompile.branch.TrueNode;
import unluac.decompile.expression.ClosureExpression;
import unluac.decompile.expression.ConstantExpression;
import unluac.decompile.expression.Expression;
import unluac.decompile.expression.FunctionCall;
import unluac.decompile.expression.TableLiteral;
import unluac.decompile.expression.TableReference;
import unluac.decompile.expression.Vararg;
import unluac.decompile.operation.CallOperation;
import unluac.decompile.operation.GlobalSet;
import unluac.decompile.operation.Operation;
import unluac.decompile.operation.RegisterSet;
import unluac.decompile.operation.ReturnOperation;
import unluac.decompile.operation.TableSet;
import unluac.decompile.operation.UpvalueSet;
import unluac.decompile.statement.Assignment;
import unluac.decompile.statement.Statement;
import unluac.decompile.target.GlobalTarget;
import unluac.decompile.target.TableTarget;
import unluac.decompile.target.Target;
import unluac.decompile.target.UpvalueTarget;
import unluac.decompile.target.VariableTarget;
import unluac.parse.LBoolean;
import unluac.parse.LFunction;
import unluac.parse.LNumber;
import unluac.parse.LUpvalue;
import unluac.util.Stack;

public class Decompiler {
  
  private final int registers;
  private final int length;
  public final Code code;
  private final Upvalues upvalues;
  public final Declaration[] declList;
  
  protected Function f;
  protected LFunction function;
  private final LFunction[] functions;  
  private final int params;
  private final int vararg;
  
  private final Op tforTarget;
  private final Op forTarget;
  /** Lua 5.4 operand encoding (k flag, immediates, dedicated K opcodes). */
  private final boolean kflag;
  /** Hidden registers before a generic for-loop's declared variables. */
  private final int tforInternal;
  /** Lua 5.2/5.3 close-JMP encoding (see {@link Version#usesCloseJump}). */
  private final boolean closeJump;
  private final boolean mainChunk;
  /** Null if the function's own names survive in its debug info. */
  private final Namer namer;

  public Decompiler(LFunction function) {
    this(function, null, -1);
  }
  
  public Decompiler(LFunction function, Declaration[] parentDecls, int line) {
    this.f = new Function(function);
    this.function = function;
    registers = function.maximumStackSize;
    length = function.code.length;
    code = new Code(function);
    if(function.header.version.usesInlineUpvalueDeclarations()) {
      fillInlineUpvalues();
    }
    if(function.stripped) {
      declList = VariableFinder.process(this, function.numParams, function.maximumStackSize);
    } else if(function.locals.length >= function.numParams) {
      declList = new Declaration[function.locals.length];
      for(int i = 0; i < declList.length; i++) {
        declList[i] = new Declaration(function.locals[i]);
      }
    } else {
      declList = new Declaration[function.numParams];
      for(int i = 0; i < declList.length; i++) {
        declList[i] = new Declaration("_ARG_" + i + "_", 0, length - 1);
      }
    }
    upvalues = new Upvalues(function, parentDecls, line);
    functions = function.functions;
    params = function.numParams;
    vararg = function.vararg;
    tforTarget = function.header.version.getTForTarget();
    forTarget = function.header.version.getForTarget();
    kflag = function.header.version.usesConstantFlag();
    tforInternal = function.header.version.getTForInternalRegisters();
    closeJump = function.header.version.usesCloseJump();
    mainChunk = parentDecls == null;
    if(function.stripped) {
      // Parameters are printed before decompile() runs, so name them now.
      namer = new Namer(upvalues.getNames());
      for(int i = 0; i < params; i++) {
        namer.name(declList[i], "A");
      }
    } else {
      namer = null;
    }
  }
  
  /**
   * Whether the JMP at {@code line} exists only for its upvalue-close side
   * effect (5.2/5.3 JMP with A != 0): either it jumps to the very next
   * instruction, or luac merged it into the loop's back jump that follows
   * it, leaving two consecutive jumps to the loop head. Such a jump must
   * not read as a break or as a loop of its own.
   */
  private boolean isCloseOnlyJump(int line) {
    if(code.offset(line) == 0) return true;
    if(closeJump && code.A(line) != 0 && line + 1 <= length && code.op(line + 1) == Op.JMP) {
      return line + 1 + code.offset(line) == line + 2 + code.offset(line + 1);
    }
    return false;
  }
  
  // ==== Version-dependent operand decoding ====
  
  /**
   * An RK operand: a constant if flagged as one (index >= 256 before 5.4, the
   * instruction's k bit in 5.4), else the register's current expression.
   */
  private Expression rk(int operand, boolean isConstant, int line) {
    if(kflag) {
      return isConstant ? f.getConstantExpression(operand) : r.getExpression(operand, line);
    } else {
      return r.getKExpression(operand, line);
    }
  }
  
  /** The RK(C) operand of a table store / SELF at {@code line}. */
  private Expression rkC(int line) {
    return rk(code.C(line), code.k(line) != 0, line);
  }
  
  /** Whether the RK(C) operand at {@code line} is a constant. */
  private boolean isConstantC(int line) {
    return kflag ? code.k(line) != 0 : f.isConstant(code.C(line));
  }
  
  /**
   * A 5.4 GETTABUP/SETTABUP key, GETFIELD/SETFIELD key or K-opcode operand:
   * always a constant in 5.4, an RK operand before that.
   */
  private Expression kOperand(int operand, int line) {
    return kflag ? f.getConstantExpression(operand) : r.getKExpression(operand, line);
  }
  
  /** A 5.4 register operand that was RK-encoded before 5.4. */
  private Expression rOperand(int operand, int line) {
    return kflag ? r.getExpression(operand, line) : r.getKExpression(operand, line);
  }
  
  /**
   * The immediate operand of a 5.4 comparison (EQI/LTI/...): the signed B
   * field, printed as a float when the C flag says the source wrote one.
   */
  private Expression immediate(int value, boolean isFloat) {
    return new ConstantExpression(new Constant(isFloat ? LNumber.makeFloat(value) : LNumber.makeInteger(value)), -1);
  }
  
  /** The test flag of TEST/TESTSET: C before 5.4, k in 5.4. */
  private boolean testFlag(int line) {
    return kflag ? code.k(line) != 0 : code.C(line) != 0;
  }
  
  /**
   * The metamethod-dispatch instruction (MMBIN/MMBINI/MMBINK) that follows
   * every 5.4 arithmetic instruction, or -1 if the next line is not one.
   */
  private int metamethodLine(int line) {
    if(line + 1 > length) return -1;
    Op op = code.op(line + 1);
    if(op == Op.MMBIN || op == Op.MMBINI || op == Op.MMBINK) return line + 1;
    return -1;
  }
  
  /** Operator symbol for a Lua 5.4 TMS event index (ltm.h). */
  private static String eventOperator(int event) {
    switch(event) {
      case 6: return "+";
      case 7: return "-";
      case 8: return "*";
      case 9: return "%";
      case 10: return "^";
      case 11: return "/";
      case 12: return "//";
      case 13: return "&";
      case 14: return "|";
      case 15: return "~";
      case 16: return "<<";
      case 17: return ">>";
      default: return null;
    }
  }
  
  private static Expression makeBinary(String op, Expression left, Expression right) {
    switch(op) {
      case "+": return Expression.makeADD(left, right);
      case "-": return Expression.makeSUB(left, right);
      case "*": return Expression.makeMUL(left, right);
      case "%": return Expression.makeMOD(left, right);
      case "^": return Expression.makePOW(left, right);
      case "/": return Expression.makeDIV(left, right);
      case "//": return Expression.makeIDIV(left, right);
      case "&": return Expression.makeBAND(left, right);
      case "|": return Expression.makeBOR(left, right);
      case "~": return Expression.makeBXOR(left, right);
      case "<<": return Expression.makeSHL(left, right);
      case ">>": return Expression.makeSHR(left, right);
      default: throw new IllegalStateException("Unknown operator: " + op);
    }
  }
  
  /**
   * A 5.4 arithmetic instruction whose second operand is an immediate (ADDI,
   * SHRI, SHLI). luac folds {@code x - 5} into {@code ADDI x -5} and
   * {@code x << 3} into {@code SHRI x -3}, recording the source operator and
   * the source constant in the trailing MMBINI (event in C, operand in sB,
   * flip in k); reconstruct from there when present.
   */
  private Expression immediateArithmetic(int line, String defaultOp) {
    Expression left = r.getExpression(code.B(line), line);
    int value = code.sC(line);
    String op = defaultOp;
    boolean flip = false;
    int mm = metamethodLine(line);
    if(mm >= 0 && code.op(mm) == Op.MMBINI) {
      String eventOp = eventOperator(code.C(mm));
      if(eventOp != null) {
        op = eventOp;
        value = code.sB(mm);
        flip = code.k(mm) != 0;
      }
    }
    Expression constant = new ConstantExpression(new Constant(value), -1);
    return flip ? makeBinary(op, constant, left) : makeBinary(op, left, constant);
  }
  
  /**
   * A 5.4 arithmetic instruction whose second operand is a constant-table
   * entry (ADDK...BXORK). The MMBINK's k flag records that the source wrote
   * the constant first ({@code 5 + x}).
   */
  private Expression constantArithmetic(int line, String op) {
    Expression left = r.getExpression(code.B(line), line);
    Expression constant = f.getConstantExpression(code.C(line));
    boolean flip = false;
    int mm = metamethodLine(line);
    if(mm >= 0 && code.op(mm) == Op.MMBINK) {
      flip = code.k(mm) != 0;
    }
    return flip ? makeBinary(op, constant, left) : makeBinary(op, left, constant);
  }
  
  /**
   * Lua 5.0/5.1 encode a closure's upvalue bindings as MOVE/GETUPVAL
   * pseudo-instructions following the CLOSURE, and leave the parsed
   * {@link LUpvalue} list empty. Decode them onto the child function's
   * upvalues so {@code instack}/{@code idx} are meaningful in every version
   * (capture analysis and {@link ClosureExpression#isUpvalueOf} rely on them).
   */
  private void fillInlineUpvalues() {
    // Note: runs from the constructor before the `functions` field is set.
    for(int line = 1; line <= length; line++) {
      if(code.op(line) == Op.CLOSURE) {
        LFunction f = function.functions[code.Bx(line)];
        for(int i = 0; i < f.numUpvalues && i < f.upvalues.length; i++) {
          int uline = line + 1 + i;
          if(uline > length) break;
          LUpvalue upvalue = f.upvalues[i];
          if(code.op(uline) == Op.MOVE) {
            upvalue.instack = true;
            upvalue.idx = code.B(uline);
          } else if(code.op(uline) == Op.GETUPVAL) {
            upvalue.instack = false;
            upvalue.idx = code.B(uline);
          }
        }
      }
    }
  }

  /**
   * Lua 5.4 {@code TBC A}: the local in register A was declared
   * {@code <close>}. Record it on the declaration so the {@code local}
   * statement prints the attribute (without it the recompiled code would not
   * close the value).
   */
  private void markToBeClosed(int register, int line) {
    Declaration decl = r.getDeclaration(register, line);
    if(decl != null) {
      decl.toBeClosed = true;
    }
  }

  /**
   * Marks every declaration whose register is captured as an upvalue by some
   * closure in this function. Matching by register alone over-approximates
   * (scoped siblings in a reused register are all marked), which only costs
   * missed folds, never a miscompile.
   */
  private void markCapturedDeclarations() {
    for(int line = 1; line <= length; line++) {
      if(code.op(line) == Op.CLOSURE) {
        LFunction f = functions[code.Bx(line)];
        for(LUpvalue upvalue : f.upvalues) {
          if(upvalue.instack) {
            for(Declaration decl : declList) {
              if(decl.register == upvalue.idx) {
                decl.captured = true;
              }
            }
          }
        }
      }
    }
  }

  /**
   * Every variable a nested function might capture. Loop variables come first:
   * they shadow a longer-lived declaration of the same register.
   */
  public Declaration[] getCapturableDeclarations() {
    List<Declaration> decls = new ArrayList<Declaration>(r.getLoopVariables());
    decls.addAll(Arrays.asList(declList));
    return decls.toArray(new Declaration[decls.size()]);
  }

  public Configuration getConfiguration() {
    return function.header.config;
  }
  
  public Version getVersion() {
    return function.header.version;
  }
  
  private Registers r;
  private Block outer;
  
  public void decompile() {
    r = new Registers(registers, length, declList, f);
    markCapturedDeclarations();
    findReverseTargets();
    handleBranches(true);
    outer = handleBranches(false);
    processSequence(1, length);
    resolveBlocks(outer);
    if(!getConfiguration().verbatim) {
      Optimizer.optimize(outer);
      Restructurer.restructure(outer, mainChunk);
    }
    if(namer != null) {
      for(Declaration decl : declList) {
        if(decl.begin == 0) namer.name(decl, "L"); // declared up front
      }
      namer.nameLocals(outer.getStatements());
    }
  }

  /**
   * Materializes block conditions and loop bounds as expression trees (see
   * {@link Block#resolve}) over the finished statement tree. Registers are
   * frozen once {@link #processSequence} returns, so resolving here yields
   * exactly what printing used to compute lazily -- but as state the
   * Optimizer can inspect and rewrite.
   */
  private static void resolveBlocks(Block block) {
    block.resolve();
    List<Statement> stmts = block.getStatements();
    if(stmts == null) return;
    for(Statement stmt : stmts) {
      if(stmt instanceof Block) {
        resolveBlocks((Block) stmt);
      }
    }
  }
  
  public void print() {
    print(new Output());
  }
  
  public void print(OutputProvider out) {
    print(new Output(out));
  }
  
  public void print(Output out) {
    handleInitialDeclares(out);
    outer.print(this, out);
  }
  
  private void handleInitialDeclares(Output out) {
    List<Declaration> initdecls = new ArrayList<Declaration>(declList.length);
    // Skip parameters and, on 5.0/5.1 only, the implicit `arg` slot; 5.2+
    // sets the vararg flag without reserving a register, and treating it as
    // an arg slot here would swallow the first genuine declaration.
    int argRegister = (getVersion().usesImplicitArgRegister() && (vararg & 1) != 0) ? 1 : 0;
    for(int i = params + argRegister; i < declList.length; i++) {
      if(declList[i].begin == 0) {
        initdecls.add(declList[i]);
      }
    }
    if(initdecls.size() > 0) {
      out.print("local ");
      out.print(initdecls.get(0).name);
      for(int i = 1; i < initdecls.size(); i++) {
        out.print(", ");
        out.print(initdecls.get(i).name);
      }
      out.println();
    }
  }
  
  public static int fb2int50(int fb) {
    return (fb & 7) << (fb >> 3);
  }
  
  public static int fb2int(int fb) {
    int exponent = (fb >> 3) & 0x1f;
    if(exponent == 0) {
      return fb;
    } else {
      return ((fb & 7) + 8) << (exponent - 1);
    }
  }
  
  private List<Operation> processLine(int line) {
    List<Operation> operations = new LinkedList<Operation>();
    int A = code.A(line);
    int B = code.B(line);
    int C = code.C(line);
    int Bx = code.Bx(line);
    switch(code.op(line)) {
      case MOVE:
        operations.add(new RegisterSet(line, A, r.getExpression(B, line)));
        break;
      case LOADK:
        operations.add(new RegisterSet(line, A, f.getConstantExpression(Bx)));
        break;
      case LOADKX:
        operations.add(new RegisterSet(line, A, f.getConstantExpression(code.Ax(line + 1))));
        skip[line + 1] = true;
        break;
      case LOADI:
        operations.add(new RegisterSet(line, A, new ConstantExpression(new Constant(code.sBx(line)), -1)));
        break;
      case LOADF:
        operations.add(new RegisterSet(line, A, new ConstantExpression(new Constant(LNumber.makeFloat(code.sBx(line))), -1)));
        break;
      case LOADBOOL:
        operations.add(new RegisterSet(line, A, new ConstantExpression(new Constant(B != 0 ? LBoolean.LTRUE : LBoolean.LFALSE), -1)));
        break;
      case LOADFALSE:
      case LFALSESKIP:
        operations.add(new RegisterSet(line, A, new ConstantExpression(new Constant(LBoolean.LFALSE), -1)));
        break;
      case LOADTRUE:
        operations.add(new RegisterSet(line, A, new ConstantExpression(new Constant(LBoolean.LTRUE), -1)));
        break;
      case LOADNIL: {
        int maximum;
        if(function.header.version.usesOldLoadNilEncoding()) {
          maximum = B;
        } else {
          maximum = A + B;
        }
        while(A <= maximum) {
          operations.add(new RegisterSet(line, A, Expression.NIL));
          A++;
        }
        break;
      }
      case GETUPVAL:
        operations.add(new RegisterSet(line, A, upvalues.getExpression(B)));
        break;
      case GETTABUP:
        operations.add(new RegisterSet(line, A, new TableReference(upvalues.getExpression(B), kOperand(C, line))));
        break;
      case GETGLOBAL:
        operations.add(new RegisterSet(line, A, f.getGlobalExpression(Bx)));
        break;
      case GETTABLE:
        operations.add(new RegisterSet(line, A, new TableReference(r.getExpression(B, line), rOperand(C, line))));
        break;
      case GETI:
        operations.add(new RegisterSet(line, A, new TableReference(r.getExpression(B, line), new ConstantExpression(new Constant(C), -1))));
        break;
      case GETFIELD:
        operations.add(new RegisterSet(line, A, new TableReference(r.getExpression(B, line), f.getConstantExpression(C))));
        break;
      case SETUPVAL:
        operations.add(new UpvalueSet(line, upvalues.getName(B), r.getExpression(A, line)));
        break;
      case SETTABUP:
        operations.add(new TableSet(line, upvalues.getExpression(A), kOperand(B, line), rkC(line), true, line));
        break;
      case SETGLOBAL:
        operations.add(new GlobalSet(line, f.getGlobalName(Bx), r.getExpression(A, line)));
        break;
      case SETTABLE:
        operations.add(new TableSet(line, r.getExpression(A, line), rOperand(B, line), rkC(line), true, line));
        break;
      case SETI:
        operations.add(new TableSet(line, r.getExpression(A, line), new ConstantExpression(new Constant(B), -1), rkC(line), true, line));
        break;
      case SETFIELD:
        operations.add(new TableSet(line, r.getExpression(A, line), f.getConstantExpression(B), rkC(line), true, line));
        break;
      case NEWTABLE:
        if(kflag) {
          // 5.4: C is the array size (plus EXTRAARG * 256 when k is set) and
          // B encodes the hash size as ceil(log2(size)) + 1; the EXTRAARG is
          // always present.
          int arraySize = C;
          if(code.k(line) != 0 && line + 1 <= length) {
            arraySize += code.Ax(line + 1) * 256;
          }
          int hashSize = B == 0 ? 0 : 1 << (B - 1);
          operations.add(new RegisterSet(line, A, new TableLiteral(arraySize, hashSize)));
          if(line + 1 <= length && code.op(line + 1) == Op.EXTRAARG) {
            skip[line + 1] = true;
          }
        } else {
          operations.add(new RegisterSet(line, A, new TableLiteral(fb2int(B), fb2int(C))));
        }
        break;
      case NEWTABLE50:
        operations.add(new RegisterSet(line, A, new TableLiteral(fb2int50(B), 1 << C)));
        break;
      case SELF: {
        // We can later determine is : syntax was used by comparing subexpressions with ==
        Expression common = r.getExpression(B, line);
        operations.add(new RegisterSet(line, A + 1, common));
        operations.add(new RegisterSet(line, A, new TableReference(common, rkC(line))));
        break;
      }
      case ADD:
        operations.add(new RegisterSet(line, A, Expression.makeADD(rOperand(B, line), rOperand(C, line))));
        break;
      case SUB:
        operations.add(new RegisterSet(line, A, Expression.makeSUB(rOperand(B, line), rOperand(C, line))));
        break;
      case MUL:
        operations.add(new RegisterSet(line, A, Expression.makeMUL(rOperand(B, line), rOperand(C, line))));
        break;
      case DIV:
        operations.add(new RegisterSet(line, A, Expression.makeDIV(rOperand(B, line), rOperand(C, line))));
        break;
      case MOD:
        operations.add(new RegisterSet(line, A, Expression.makeMOD(rOperand(B, line), rOperand(C, line))));
        break;
      case POW:
        operations.add(new RegisterSet(line, A, Expression.makePOW(rOperand(B, line), rOperand(C, line))));
        break;
      case IDIV:
        operations.add(new RegisterSet(line, A, Expression.makeIDIV(rOperand(B, line), rOperand(C, line))));
        break;
      case BAND:
        operations.add(new RegisterSet(line, A, Expression.makeBAND(rOperand(B, line), rOperand(C, line))));
        break;
      case BOR:
        operations.add(new RegisterSet(line, A, Expression.makeBOR(rOperand(B, line), rOperand(C, line))));
        break;
      case BXOR:
        operations.add(new RegisterSet(line, A, Expression.makeBXOR(rOperand(B, line), rOperand(C, line))));
        break;
      case SHL:
        operations.add(new RegisterSet(line, A, Expression.makeSHL(rOperand(B, line), rOperand(C, line))));
        break;
      case SHR:
        operations.add(new RegisterSet(line, A, Expression.makeSHR(rOperand(B, line), rOperand(C, line))));
        break;
      case ADDI:
        operations.add(new RegisterSet(line, A, immediateArithmetic(line, "+")));
        break;
      case SHRI:
        operations.add(new RegisterSet(line, A, immediateArithmetic(line, ">>")));
        break;
      case SHLI:
        operations.add(new RegisterSet(line, A, immediateArithmetic(line, "<<")));
        break;
      case ADDK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "+")));
        break;
      case SUBK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "-")));
        break;
      case MULK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "*")));
        break;
      case MODK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "%")));
        break;
      case POWK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "^")));
        break;
      case DIVK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "/")));
        break;
      case IDIVK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "//")));
        break;
      case BANDK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "&")));
        break;
      case BORK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "|")));
        break;
      case BXORK:
        operations.add(new RegisterSet(line, A, constantArithmetic(line, "~")));
        break;
      case MMBIN:
      case MMBINI:
      case MMBINK:
        /* Metamethod dispatch for the preceding arithmetic; no source effect. */
        break;
      case EXTRAARG:
      case VARARGPREP:
        /* Data / prologue; no source effect. */
        break;
      case TBC:
        markToBeClosed(A, line);
        break;
      case UNM:
        operations.add(new RegisterSet(line, A, Expression.makeUNM(r.getExpression(B, line))));
        break;
      case NOT:
        operations.add(new RegisterSet(line, A, Expression.makeNOT(r.getExpression(B, line))));
        break;
      case LEN:
        operations.add(new RegisterSet(line, A, Expression.makeLEN(r.getExpression(B, line))));
        break;
      case BNOT:
        operations.add(new RegisterSet(line, A, Expression.makeBNOT(r.getExpression(B, line))));
        break;
      case CONCAT: {
        // 5.0-5.3: R(A) := R(B) .. ... .. R(C); 5.4: R[A] := R[A] .. ... .. R[A+B-1]
        int first = kflag ? A : B;
        int last = kflag ? A + B - 1 : C;
        Expression value = r.getExpression(last, line);
        //Remember that CONCAT is right associative.
        while(last-- > first) {
          value = Expression.makeCONCAT(r.getExpression(last, line), value);
        }
        operations.add(new RegisterSet(line, A, value));        
        break;
      }
      case JMP:
      case EQ:
      case LT:
      case LE:
      case EQK:
      case EQI:
      case LTI:
      case LEI:
      case GTI:
      case GEI:
      case TEST:
      case TESTSET:
      case TEST50:
        /* Do nothing ... handled with branches */
        break;
      case CALL: {
        boolean multiple = (C >= 3 || C == 0);
        if(B == 0) B = registers - A;
        if(C == 0) C = registers - A + 1;
        Expression function = r.getExpression(A, line);
        Expression[] arguments = new Expression[B - 1];
        for(int register = A + 1; register <= A + B - 1; register++) {
          arguments[register - A - 1] = r.getExpression(register, line);
        }
        FunctionCall value = new FunctionCall(function, arguments, multiple);
        if(C == 1) {
          operations.add(new CallOperation(line, value));
        } else {
          if(C == 2 && !multiple) {
            operations.add(new RegisterSet(line, A, value));
          } else {
            for(int register = A; register <= A + C - 2; register++) {
              operations.add(new RegisterSet(line, register, value));
            }
          }
        }
        break;
      }
      case TAILCALL: {
        if(B == 0) B = registers - A;
        Expression function = r.getExpression(A, line);
        Expression[] arguments = new Expression[B - 1];
        for(int register = A + 1; register <= A + B - 1; register++) {
          arguments[register - A - 1] = r.getExpression(register, line);
        }
        FunctionCall value = new FunctionCall(function, arguments, true);
        operations.add(new ReturnOperation(line, value));
        skip[line + 1] = true;
        break;
      }
      case RETURN: {
        if(B == 0) B = registers - A + 1;
        Expression[] values = new Expression[B - 1];
        for(int register = A; register <= A + B - 2; register++) {
          values[register - A] = r.getExpression(register, line);
        }
        operations.add(new ReturnOperation(line, values));
        break;
      }
      case RETURN0:
        operations.add(new ReturnOperation(line, new Expression[0]));
        break;
      case RETURN1:
        operations.add(new ReturnOperation(line, new Expression[] {r.getExpression(A, line)}));
        break;
      case FORLOOP:
      case FORPREP:
      case TFORPREP:
      case TFORCALL:
      case TFORLOOP:
        /* Do nothing ... handled with branches */
        break;
      case SETLIST50:
      case SETLISTO: {
        Expression table = r.getValue(A, line);
        int n = Bx % 32;
        for(int i = 1; i <= n + 1; i++) {
          operations.add(new TableSet(line, table, new ConstantExpression(new Constant(Bx - n + i), -1), r.getExpression(A + i, line), false, r.getUpdated(A + i, line)));
        }
        break;
      }
      case SETLIST: {
        int base;
        if(kflag) {
          // 5.4: C is the count of elements already stored (plus EXTRAARG * 256
          // when k is set); R[A][C + i] := R[A + i].
          base = C;
          if(code.k(line) != 0) {
            base += code.Ax(line + 1) * 256;
            skip[line + 1] = true;
          }
        } else {
          if(C == 0) {
            C = code.codepoint(line + 1);
            skip[line + 1] = true;
          }
          base = (C - 1) * 50;
        }
        if(B == 0) {
          B = registers - A - 1;
        }
        Expression table = r.getValue(A, line);
        for(int i = 1; i <= B; i++) {
          operations.add(new TableSet(line, table, new ConstantExpression(new Constant(base + i), -1), r.getExpression(A + i, line), false, r.getUpdated(A + i, line)));
        }
        break;
      }
      case CLOSE:
        break;
      case CLOSURE: {
        LFunction f = functions[Bx];
        operations.add(new RegisterSet(line, A, new ClosureExpression(f, declList, line + 1)));
        if(function.header.version.usesInlineUpvalueDeclarations()) {
          // Skip upvalue declarations
          for(int i = 0; i < f.numUpvalues; i++) {
            skip[line + 1 + i] = true;
          }
        }
        break;
      }
      case VARARG: {
        // The result count is B before 5.4 and C in 5.4.
        int count = kflag ? C : B;
        boolean multiple = (count != 2);
        if(count == 1) throw new IllegalStateException();
        if(count == 0) count = registers - A + 1;
        Expression value = new Vararg(count - 1, multiple);
        for(int register = A; register <= A + count - 2; register++) {
          operations.add(new RegisterSet(line, register, value));
        }
        break;
      }
      default:
        throw new IllegalStateException("Illegal instruction: " + code.op(line));
    }
    return operations;
  }
  
  /**
   * When lines are processed out of order, they are noted
   * here so they can be skipped when encountered normally.
   */
  boolean[] skip;

  /**
   * Precalculated array of which lines are the targets of
   * jump instructions that go backwards... such targets
   * must be at the statement/block level in the outputted
   * code (they cannot be mid-expression).
   */
  boolean[] reverseTarget;
  /** Lines that some JMP, in either direction, goes to. */
  private boolean[] jumpTarget;

  private void findReverseTargets() {
    reverseTarget = new boolean[length + 1];
    Arrays.fill(reverseTarget, false);
    jumpTarget = new boolean[length + 1];
    for(int line = 1; line <= length; line++) {
      if(code.op(line) == Op.JMP) {
        int target = line + 1 + code.offset(line);
        jumpTarget[target] = true;
        if(target <= line) reverseTarget[target] = true;
      }
    }
  }
  
  private Assignment processOperation(Operation operation, int line, int nextLine, Block block) {
    Assignment assign = null;
    boolean wasMultiple = false;
    Statement stmt = operation.process(r, block);
    if(stmt != null) {
      if(stmt instanceof Assignment) {
        assign = (Assignment) stmt;
        if(!assign.getFirstValue().isMultiple()) {
          block.addStatement(stmt);
        } else {
          wasMultiple = true;
        }
      } else {
        block.addStatement(stmt);
      }
      //System.out.println("-- added statemtent @" + line);
      if(assign != null) {
        //System.out.println("-- checking for multiassign @" + nextLine);
        // (Skipped lines include a 5.0/5.1 closure's upvalue pseudo-MOVEs.)
        while(nextLine < block.end && !skip[nextLine] && isMoveIntoTarget(nextLine)) {
          //System.out.println("-- found multiassign @" + nextLine);
          Target target = getMoveIntoTargetTarget(nextLine, line + 1);
          Expression value = getMoveIntoTargetValue(nextLine, line + 1); //updated?
          assign.addFirst(target, value);
          skip[nextLine] = true;
          nextLine++;
        }
        if(wasMultiple && !assign.getFirstValue().isMultiple()) {
          block.addStatement(stmt);
        }
      }
    }
    return assign;
  }
  
  private void processSequence(int begin, int end) {
    int blockIndex = 1;
    Stack<Block> blockStack = new Stack<Block>();
    blockStack.push(blocks.get(0));
    skip = new boolean[end + 1];
    for(int line = begin; line <= end; line++) {
      /*
      System.out.print("-- line " + line + "; R[0] = ");
      r.getValue(0, line).print(new Output());
      System.out.println();
      System.out.print("-- line " + line + "; R[1] = ");
      r.getValue(1, line).print(new Output());
      System.out.println();
      System.out.print("-- line " + line + "; R[2] = ");
      r.getValue(2, line).print(new Output());
      System.out.println();
      */
      Operation blockHandler = null;
      while(blockStack.peek().end <= line) {
        Block block = blockStack.pop();
        blockHandler = block.process(this);
        if(blockHandler != null) {
          break;
        }
      }
      if(blockHandler == null) {
        while(blockIndex < blocks.size() && blocks.get(blockIndex).begin <= line) {
          blockStack.push(blocks.get(blockIndex++));
        }
      }
      Block block = blockStack.peek();
      r.startLine(line); //Must occur AFTER block.rewrite
      if(skip[line]) {
        List<Declaration> newLocals = r.getNewLocals(line);
        if(!newLocals.isEmpty()) {
          Assignment assign = new Assignment();
          assign.declare(newLocals.get(0).begin);
          for(Declaration decl : newLocals) {
            assign.addLast(new VariableTarget(decl), r.getValue(decl.register, line));
          }
          blockStack.peek().addStatement(assign);
        }
        continue;
      }
      List<Operation> operations = processLine(line);
      List<Declaration> newLocals = r.getNewLocals(blockHandler == null ? line : line - 1);
      //List<Declaration> newLocals = r.getNewLocals(line);
      Assignment assign = null;
      if(blockHandler == null) {
        if(code.op(line) == Op.LOADNIL) {
          assign = new Assignment();
          int count = 0;
          for(Operation operation : operations) {
            RegisterSet set = (RegisterSet) operation;
            operation.process(r, block);
            if(r.isAssignable(set.register, set.line)) {
              assign.addLast(r.getTarget(set.register, set.line), set.value);
              count++;
            }
          }
          if(count > 0) {
            block.addStatement(assign);
          }
        } else if(code.op(line) == Op.TFORPREP) {
          // Lua5.0 FORPREP - no assignments
          newLocals.clear();
        } else {
          //System.out.println("-- Process iterating ... ");
          for(Operation operation : operations) {
            //System.out.println("-- iter");
            Assignment temp = processOperation(operation, line, line + 1, block);
            if(temp != null) {
              assign = temp;
              //System.out.print("-- top assign -> "); temp.getFirstTarget().print(new Output()); System.out.println();
            }
          }
          if(assign != null && assign.getFirstValue().isMultiple()) {
            block.addStatement(assign);
          }
        }
      } else {
        assign = processOperation(blockHandler, line, line, block);
      }
      if(assign != null) {
        if(!newLocals.isEmpty()) {
          assign.declare(newLocals.get(0).begin);
          for(Declaration decl : newLocals) {
            //System.out.println("-- adding decl @" + line);
            assign.addLast(new VariableTarget(decl), r.getValue(decl.register, line + 1));
          }
          //blockStack.peek().addStatement(assign);
        }
      }
      if(blockHandler == null) {
        if(assign != null) {
          
        } else if(!newLocals.isEmpty() && code.op(line) != Op.FORPREP) {
          if(code.op(line) != Op.JMP || code.op(line + 1 + code.offset(line)) != tforTarget) {
            assign = new Assignment();
            assign.declare(newLocals.get(0).begin);
            for(Declaration decl : newLocals) {
              assign.addLast(new VariableTarget(decl), r.getValue(decl.register, line));
            }
            blockStack.peek().addStatement(assign);
          }
        }
      }
      if(blockHandler != null) {
        //System.out.println("-- repeat @" + line);
        line--;
        continue;
      }
    }    
  }
  
  private boolean isMoveIntoTarget(int line) {
    switch(code.op(line)) {
      case MOVE:
        return r.isAssignable(code.A(line), line) && !r.isLocal(code.B(line), line);
      case SETUPVAL:
      case SETGLOBAL:
        return !r.isLocal(code.A(line), line);
      case SETTABLE:
      case SETTABUP:
      case SETI:
      case SETFIELD: {
        int C = code.C(line);
        if(isConstantC(line)) {
          return false;
        } else {
          return !r.isLocal(C, line);
        }
      }
      default:
        return false;
    }
  }
  
  private Target getMoveIntoTargetTarget(int line, int previous) {
    switch(code.op(line)) {
      case MOVE:
        return r.getTarget(code.A(line), line);
      case SETUPVAL:
        return new UpvalueTarget(upvalues.getName(code.B(line)));
      case SETGLOBAL:
        return new GlobalTarget(f.getGlobalName(code.Bx(line)));
      case SETTABLE:
        return new TableTarget(r.getExpression(code.A(line), previous), rOperand(code.B(line), previous));
      case SETTABUP: {
        int A = code.A(line);
        int B = code.B(line);
        return new TableTarget(upvalues.getExpression(A), kOperand(B, previous));
      }
      case SETI:
        return new TableTarget(r.getExpression(code.A(line), previous), new ConstantExpression(new Constant(code.B(line)), -1));
      case SETFIELD:
        return new TableTarget(r.getExpression(code.A(line), previous), f.getConstantExpression(code.B(line)));
      default:
        throw new IllegalStateException();
    }
  }
  
  private Expression getMoveIntoTargetValue(int line, int previous) {
    int A = code.A(line);
    int B = code.B(line);
    int C = code.C(line);
    switch(code.op(line)) {
      case MOVE:
        return r.getValue(B, previous);
      case SETUPVAL:
      case SETGLOBAL:
        return r.getExpression(A, previous);
      case SETTABLE:
      case SETTABUP:
      case SETI:
      case SETFIELD:
        if(isConstantC(line)) {
          throw new IllegalStateException();
        } else {
          return r.getExpression(C, previous);
        }
      default:
        throw new IllegalStateException();
    }
  }
  
  private ArrayList<Block> blocks;
  
  private OuterBlock handleBranches(boolean first) {
    List<Block> oldBlocks = blocks;
    blocks = new ArrayList<Block>();
    OuterBlock outer = new OuterBlock(function, length);
    blocks.add(outer);
    boolean[] isBreak = new boolean[length + 1];
    // A synthesized break (5.2-style collapsed `if cond then break end`) sits
    // on a line whose real instruction is something else (the loop's closing
    // jump or FORLOOP). It participates in isBreak so the JMP handler doesn't
    // double-parse its line, but checks that ask "is this instruction a break
    // JMP" (while-vs-repeat discrimination, ends-with-break detection) must
    // ignore it.
    boolean[] syntheticBreak = new boolean[length + 1];
    boolean[] loopRemoved = new boolean[length + 1];
    if(!first) {
      for(Block block : oldBlocks) {
        if(block instanceof AlwaysLoop) {
          blocks.add(block);
        }
        if(block instanceof Break) {
          blocks.add(block);
          isBreak[block.begin] = true;
          if(((Break) block).synthetic) {
            syntheticBreak[block.begin] = true;
          }
        }
      }
      List<Block> delete = new LinkedList<Block>();
      for(Block block : blocks) {
        if(block instanceof AlwaysLoop) {
          for(Block block2 : blocks) {
            if(block != block2) {
              if(block.begin == block2.begin) {
                if(block.end < block2.end) {
                  delete.add(block);
                  loopRemoved[block.end - 1] = true;
                } else {
                  delete.add(block2);
                  loopRemoved[block2.end - 1] = true;
                }
              }
            }
          }
        }
      }
      for(Block block : delete) {
        blocks.remove(block);
      }
    }
    skip = new boolean[length + 1];
    Stack<Branch> stack = new Stack<Branch>();
    boolean reduce = false;
    boolean testset = false;
    int testsetend = -1;
    for(int line = 1; line <= length; line++) {
      if(!skip[line]) {
        switch(code.op(line)) {
          case EQ:
          case LT:
          case LE: {
            // 5.0-5.3: op A B C compares RK(B) with RK(C), A inverts.
            // 5.4: op A B k compares R[A] with R[B], k inverts.
            int left = kflag ? code.A(line) : code.B(line);
            int right = kflag ? code.B(line) : code.C(line);
            boolean invert = kflag ? code.k(line) != 0 : code.A(line) != 0;
            int end = conditionTarget(line + 1);
            Branch node;
            switch(code.op(line)) {
              case EQ:
                node = new EQNode(left, right, invert, line, line + 2, end);
                break;
              case LT:
                node = new LTNode(left, right, invert, line, line + 2, end);
                break;
              default:
                node = new LENode(left, right, invert, line, line + 2, end);
                break;
            }
            pushCompare(stack, node);
            skip[line + 1] = true;
            continue;
          }
          case EQK: {
            int end = conditionTarget(line + 1);
            pushCompare(stack, new CompareKNode(code.A(line), f.getConstantExpression(code.B(line)), "==", code.k(line) != 0, line, line + 2, end));
            skip[line + 1] = true;
            continue;
          }
          case EQI:
          case LTI:
          case LEI:
          case GTI:
          case GEI: {
            int end = conditionTarget(line + 1);
            String op;
            switch(code.op(line)) {
              case EQI: op = "=="; break;
              case LTI: op = "<"; break;
              case LEI: op = "<="; break;
              case GTI: op = ">"; break;
              default: op = ">="; break;
            }
            Expression constant = immediate(code.sB(line), code.C(line) != 0);
            pushCompare(stack, new CompareKNode(code.A(line), constant, op, code.k(line) != 0, line, line + 2, end));
            skip[line + 1] = true;
            continue;
          }
          case TEST:
            stack.push(new TestNode(code.A(line), testFlag(line), line, line + 2, conditionTarget(line + 1)));
            skip[line + 1] = true;
            continue;
          case TESTSET:
            testset = true;
            testsetend = conditionTarget(line + 1);
            stack.push(new TestSetNode(code.A(line), code.B(line), testFlag(line), line, line + 2, testsetend));
            skip[line + 1] = true;            
            continue;
          case TEST50:
            if(code.A(line) == code.B(line)) {
              stack.push(new TestNode(code.A(line), code.C(line) != 0, line, line + 2, conditionTarget(line + 1)));
            } else {
              testset = true;
              testsetend = conditionTarget(line + 1);
              stack.push(new TestSetNode( code.A(line), code.B(line), code.C(line) != 0, line, line + 2, testsetend));
            }
            skip[line + 1] = true;
            continue;
          case JMP: {
            reduce = true;
            int tline = line + 1 + code.offset(line);
            if(tline >= 2 && code.isLoadBoolSkip(tline - 1)) {
              stack.push(new TrueNode(code.A(tline - 1), false, line, line + 1, tline));
              skip[line + 1] = true;
            } else if(!kflag && code.op(tline) == tforTarget && !skip[tline]) {
              int A = code.A(tline);
              int C = code.C(tline);
              if(C == 0) throw new IllegalStateException();
              int setupStart = loopSetupStart(line, A);
              r.setInternalLoopVariable(A, tline, line + 1, setupStart); //TODO: end?
              r.setInternalLoopVariable(A + 1, tline, line + 1, setupStart);
              r.setInternalLoopVariable(A + 2, tline, line + 1, setupStart);
              for(int index = 1; index <= C; index++) {
                r.setExplicitLoopVariable(A + 2 + index, line, tline + 2); //TODO: end?
              }
              skip[tline] = true;
              skip[tline + 1] = true;
              blocks.add(new TForBlock(function, line + 1, tline + 2, A, C, r));
            } else if(code.op(tline) == forTarget && !skip[tline]) {
              int A = code.A(tline);
              int setupStart = loopSetupStart(line, A);
              r.setInternalLoopVariable(A, tline, line + 1, setupStart); //TODO: end?
              r.setInternalLoopVariable(A + 1, tline, line + 1, setupStart);
              r.setInternalLoopVariable(A + 2, tline, line + 1, setupStart);
              skip[tline] = true;
              blocks.add(new ForBlock(function, line + 1, tline + 1, A, r));
            } else if(code.offset(line) == 2 && code.isLoadBoolSkip(line + 1)) {
              /* This is the tail of a boolean set with a compare node and assign node */
              blocks.add(new BooleanIndicator(function, line));
            } else if(code.op(tline) == Op.JMP && code.offset(tline) + tline == line) {
              if(first)
                blocks.add(new AlwaysLoop(function, line, tline+1));
              skip[tline] = true;
            } else {
              /*
              for(Block block : blocks) {
                if(!block.breakable() && block.end == tline) {
                  block.end = line;
                }
              }
              */
              if(isCloseOnlyJump(line)) {
                /* Exists only for its upvalue-close side effect. */
              } else if(isAfterFinalContinue(line)) {
                /* `else break end`: the condition was threaded past the
                 * break, straight to the loop exit. */
              } else if(isFinalContinue(line)) {
                /* The jump over such an else, threaded to the loop head. */
              } else if(first || loopRemoved[line] || reverseTarget[line+1]) {
                if(!isBreak[line]) {
                  if(tline > line) {
                    isBreak[line] = true;
                    blocks.add(new Break(function, line, tline));
                  } else {
                    Block enclosing = enclosingBreakableBlock(line);
                    if(enclosing != null && enclosing.breakable() && code.op(enclosing.end) == Op.JMP && code.offset(enclosing.end) + enclosing.end + 1 == tline) {
                      isBreak[line] = true;
                      blocks.add(new Break(function, line, enclosing.end));
                    } else {
                      /* The same loop may already be represented by an
                       * AlwaysLoop carried over from the first pass; adding
                       * it again would print a doubled `while true do`
                       * whose break only exits the inner copy. */
                      boolean duplicate = false;
                      for(Block block : blocks) {
                        if(block instanceof AlwaysLoop && block.begin == tline && block.end == line + 1) {
                          duplicate = true;
                          break;
                        }
                      }
                      if(!duplicate) {
                        blocks.add(new AlwaysLoop(function, tline, line + 1));
                      }
                    }
                    
                  }
                }
              }
            }
            break;
          }
          case FORPREP: {
            reduce = true;
            blocks.add(new ForBlock(function, line + 1, line + 2 + code.offset(line), code.A(line), r));
            skip[line + 1 + code.offset(line)] = true;
            int setupStart = loopSetupStart(line, code.A(line));
            r.setInternalLoopVariable(code.A(line), line, line + 2 + code.offset(line), setupStart);
            r.setInternalLoopVariable(code.A(line) + 1, line, line + 2 + code.offset(line), setupStart);
            r.setInternalLoopVariable(code.A(line) + 2, line, line + 2 + code.offset(line), setupStart);
            r.setExplicitLoopVariable(code.A(line) + 3, line, line + 2 + code.offset(line));
            break;
          }
          case FORLOOP:
            /* Should be skipped by preceding FORPREP */
            throw new IllegalStateException();
          case TFORPREP: {
            reduce = true;
            int tline = line + 1 + code.offset(line);
            int A = code.A(tline);
            int C = code.C(tline);
            int setupStart = loopSetupStart(line, A);
            if(kflag) {
              // 5.4: TFORPREP jumps forward to TFORCALL; TFORLOOP follows it.
              // Four hidden registers (iterator, state, control, closing value)
              // precede the declared variables.
              for(int i = 0; i < tforInternal; i++) {
                r.setInternalLoopVariable(A + i, tline, line + 1, setupStart);
              }
              for(int index = 1; index <= C; index++) {
                r.setExplicitLoopVariable(A + tforInternal - 1 + index, line, tline + 2);
              }
            } else {
              // 5.0: TFORPREP jumps forward to TFORLOOP.
              r.setInternalLoopVariable(A, tline, line + 1, setupStart); // TODO: end?
              r.setInternalLoopVariable(A + 1, tline, line + 1, setupStart);
              r.setInternalLoopVariable(A + 2, tline, line + 1, setupStart);
              for(int index = 1; index <= C; index++) {
                r.setExplicitLoopVariable(A + 2 + index, line, tline + 2); // TODO: end?
              }
            }
            skip[tline] = true;
            skip[tline + 1] = true;
            blocks.add(new TForBlock(function, line + 1, tline + 2, A, C, r));
            break;
          }
          default:
            reduce = isStatement(line);
            break;
        }
      }

      if((line + 1) <= length && reverseTarget[line + 1]) {
        reduce = true;
      }
      if(testset && testsetend == line + 1) {
        reduce = true;
      }
      if(stack.isEmpty()) {
        reduce = false;
      }
      if(reduce) {
        reduce = false;
        Stack<Branch> conditions = new Stack<Branch>();
        Stack<Stack<Branch>> backups = new Stack<Stack<Branch>>();
        do {
          boolean isAssignNode = stack.peek() instanceof TestSetNode;
          int assignEnd = stack.peek().end;
          boolean compareCorrect = false;
          if(stack.peek() instanceof TrueNode) {
            isAssignNode = true;
            compareCorrect = true;
            //assignEnd = stack.peek().begin;
            if(code.isLoadBoolSkip(assignEnd)) {
              assignEnd += 2;
            } else {
              assignEnd += 1;
            }
            //System.exit(0);
          } else if(stack.peek().isCompareSet) {
            //System.err.println("c" + stack.peek().setTarget); 
            if(!code.isLoadBoolSkip(stack.peek().begin)) {
              isAssignNode = true;
              if(code.isLoadBoolSkip(assignEnd)) {
                assignEnd += 2;
              } else {
                assignEnd += 1;
              }
              compareCorrect = true;
            }
          } else if(assignEnd - 3 >= 1 && code.isLoadBoolSkip(assignEnd - 2) && code.op(assignEnd - 3) == Op.JMP && code.offset(assignEnd - 3) == 2) {
            if(stack.peek() instanceof TestNode) {
              TestNode node = (TestNode) stack.peek();
              if(node.test == code.A(assignEnd - 2)) {
                isAssignNode = true;
              }
            }
          } else if(assignEnd - 2 >= 1 && code.isLoadBoolSkip(assignEnd - 1) && code.op(assignEnd - 2) == Op.JMP && code.offset(assignEnd - 2) == 2) {
            if(stack.peek() instanceof TestNode) {
              isAssignNode = true;
              assignEnd += 1;
            }
          } else if(assignEnd - 1 >= 1 && assignEnd <= length && code.isLoadBoolSkip(assignEnd) && code.op(assignEnd - 1) == Op.JMP && code.offset(assignEnd - 1) == 2) {
            if(stack.peek() instanceof TestNode) {
              isAssignNode = true;
              assignEnd += 2;
            }
          } else if(assignEnd - 1 >= 1 && r.isLocal(getAssignment(assignEnd - 1), assignEnd - 1) && assignEnd > stack.peek().line) {
            Declaration decl = r.getDeclaration(getAssignment(assignEnd - 1), assignEnd - 1);
            if(decl.begin == assignEnd - 1 && decl.end > assignEnd - 1) {
              isAssignNode = true;
            }
          }
          if(!compareCorrect && assignEnd - 1 == stack.peek().begin && code.isLoadBoolSkip(stack.peek().begin)) {
            backup = null;
            int begin = stack.peek().begin;
            assignEnd = begin + 2;
            int target = code.A(begin);
            conditions.push(popCompareSetCondition(stack, assignEnd, target));
            conditions.peek().setTarget = target;
            conditions.peek().end = assignEnd;
            conditions.peek().begin = begin;
          } else if(isAssignNode) {
            backup = null;
            int target = stack.peek().setTarget;
            int begin = stack.peek().begin;
            conditions.push(popSetCondition(stack, assignEnd, target));
            conditions.peek().setTarget = target;
            conditions.peek().end = assignEnd;
            conditions.peek().begin = begin;
          } else {
            backup = new Stack<Branch>();
            conditions.push(popCondition(stack));
            backup.reverse();
          }
          backups.push(backup);
        } while(!stack.isEmpty());
        do {
          Branch cond = conditions.pop();
          Stack<Branch> backup = backups.pop();
          int breakTarget = breakTarget(cond.begin);
          boolean breakable = (breakTarget >= 1);
          if(breakable && code.op(breakTarget) == Op.JMP && breakTarget != cond.end) {
            breakTarget += 1 + code.offset(breakTarget);
          }
          if(breakable && breakTarget == cond.end && !cond.isSet) {
            Block immediateEnclosing = enclosingBlock(cond.begin);
            Block breakableEnclosing = enclosingBreakableBlock(cond.begin);
            int loopstart = immediateEnclosing.end;
            if(immediateEnclosing == breakableEnclosing) loopstart--;
            boolean foundBreak = false;
            for(int iline = loopstart; iline >= Math.max(cond.begin, immediateEnclosing.begin); iline--) {
              if(code.op(iline) == Op.JMP && iline + 1 + code.offset(iline) == breakTarget) {
                cond.end = iline;
                foundBreak = true;
                break;
              }
            }
            if(!foundBreak) {
              addCollapsedBreak(cond, breakTarget, isBreak, syntheticBreak, backup);
              continue;
            }
          }
          /* A branch has a tail if the instruction just before the end target is JMP */
          boolean hasTail = cond.end >= 2 && code.op(cond.end - 1) == Op.JMP;
          /* This is the target of the tail JMP */
          int tail = hasTail ? cond.end + code.offset(cond.end - 1) : -1;
          int originalTail = tail;
          Block enclosing = enclosingUnprotectedBlock(cond.begin);
          /* Checking enclosing unprotected block to undo JMP redirects. */
          if(enclosing != null) {
            //System.err.println("loopback: " + enclosing.getLoopback());
            //System.err.println("cond.end: " + cond.end);
            //System.err.println("tail    : " + tail);
            if(enclosing.getLoopback() == cond.end) {
              cond.end = enclosing.end - 1;
              hasTail = cond.end >= 2 && code.op(cond.end - 1) == Op.JMP;
              tail = hasTail ? cond.end + code.offset(cond.end - 1) : -1;
            }
            if(hasTail && enclosing.getLoopback() == tail) {
              tail = enclosing.end - 1;
            }
          }
          if(cond.isSet) {
            boolean empty = cond.begin == cond.end;
            if(code.op(cond.begin) == Op.JMP && code.offset(cond.begin) == 2 && code.isLoadBoolSkip(cond.begin + 1)) {
              empty = true;
            }
            blocks.add(new SetBlock(function, cond, cond.setTarget, line, cond.begin, cond.end, empty, r));
          } else if(code.isLoadBoolSkip(cond.begin)) {
            int begin = cond.begin;
            int target = code.A(begin);
            if(!code.loadBoolValue(begin)) {
              cond = cond.invert();
            }
            blocks.add(new CompareBlock(function, begin, begin + 2, target, cond));
          } else if(cond.end < cond.begin) {
            if(isBreak[cond.end - 1] && !syntheticBreak[cond.end - 1]) {
              skip[cond.end - 1] = true;
              blocks.add(new WhileBlock(function, cond.invert(), originalTail, r));
            } else {
              blocks.add(new RepeatBlock(function, cond, r));
            }
          } else if(hasTail) {
            boolean isEndCondJump = isConditionalOp(code.op(cond.end - 2));
            if(tail > cond.end || (tail == cond.end && !isEndCondJump)) {
              Op op = code.op(tail - 1);
              int sbx = code.offset(tail - 1);
              int loopback2 = tail + sbx;
              boolean isBreakableLoopEnd = function.header.version.isBreakableLoopEnd(op);
              if(isBreakableLoopEnd && loopback2 <= cond.begin && !(isBreak[tail - 1] && !syntheticBreak[tail - 1])) {
                /* (ends with break) */
                blocks.add(new IfThenEndBlock(function, cond, backup, r));
              } else {
                skip[cond.end - 1] = true; //Skip the JMP over the else block
                boolean emptyElse = tail == cond.end;
                IfThenElseBlock ifthen = new IfThenElseBlock(function, cond, originalTail, emptyElse, r);
                blocks.add(ifthen);
                
                if(!emptyElse) {
                  ElseEndBlock elseend = new ElseEndBlock(function, cond.end, tail);
                  blocks.add(elseend);
                }
              }
            } else {
              int loopback = tail;
              boolean existsStatement = false;
              for(int sl = loopback; sl < cond.begin; sl++) {
                if(!skip[sl] && isStatement(sl)) {
                  existsStatement = true;
                  break;
                }
              }
              if(loopback < cond.begin && existsStatement && !isEndCondJump && hasLaterBackJump(cond.end, loopback)) {
                /* The loop goes on past the condition's target, so that is
                 * not its exit: this is an if-else ending the loop body, with
                 * the jump over the else threaded to the loop head. Only the
                 * first pass gets here; the second knows the whole loop and
                 * undoes the redirect above. */
                blocks.add(new IfThenEndBlock(function, cond, backup, r));
              } else if(loopback < cond.begin && existsStatement) {
                /* 5.2-style `if cond then break end` inside a while/repeat
                 * whose block does not exist yet (conditions pop innermost
                 * first): the condition's false-edge lands one past the
                 * enclosing loop's backward jump, i.e. at the loop exit --
                 * only a collapsed break jumps there. */
                addCollapsedBreak(cond, cond.end, isBreak, syntheticBreak, backup);
              } else if(loopback >= cond.begin || existsStatement) {
                blocks.add(new IfThenEndBlock(function, cond, backup, r));
              } else {
                skip[cond.end - 1] = true;
                blocks.add(new WhileBlock(function, cond, originalTail, r));
              }
            }
          } else {
            blocks.add(new IfThenEndBlock(function, cond, backup, r));
          }
        } while(!conditions.isEmpty());
      }
    }
    // Chain-derived locals (Phase 3) carry a tight [begin, end] from
    // def-use analysis, computed before blocks existed. Snap each such scope
    // out to the innermost existing block that already covers the whole live
    // range, so a function-wide or block-wide local reuses that block instead
    // of forcing a spurious do..end. The extension is capped at the decl's
    // activityLimit (the line before the register's next chain), so two
    // variables sharing one register never overlap; when no block fits within
    // that cap the decl keeps its tight scope and a do..end is emitted below.
    for(Declaration decl : declList) {
      if(decl.activityLimit >= 0 && !decl.forLoop && !decl.forLoopExplicit && decl.begin > 0) {
        int bestScopeEnd = -1;
        for(Block block : blocks) {
          if(!block.contains(decl.begin)) continue;
          int se = block.scopeEnd();
          if(se >= decl.end && se <= decl.activityLimit) {
            if(bestScopeEnd < 0 || se < bestScopeEnd) {
              bestScopeEnd = se;
            }
          }
        }
        if(bestScopeEnd >= 0) {
          decl.end = bestScopeEnd;
        }
      }
    }
    //Find variables whose scope isn't controlled by existing blocks:
    for(Declaration decl : declList) {
      if(!decl.forLoop && !decl.forLoopExplicit) {
        boolean needsDoEnd = true;
        for(Block block : blocks) {
          if(block.contains(decl.begin)) {
            if(scopeEndMatches(block, decl.end)) {
              needsDoEnd = false;
              break;
            }
          }
        }
        if(needsDoEnd) {
          //Without accounting for the order of declarations, we might
          //create another do..end block later that would eliminate the
          //need for this one. But order of decls should fix this.
          blocks.add(new DoEndBlock(function, decl.begin, decl.end + 1));
        }
      }
    }
    // Remove breaks that were later parsed as else jumps. Only JMP-derived
    // breaks qualify: a synthesized break (5.2-style collapsed
    // `if cond then break end`) has no JMP of its own and must survive.
    ListIterator<Block> iter = blocks.listIterator();
    while(iter.hasNext()) {
      Block block = iter.next();
      if(skip[block.begin] && block instanceof Break && !((Break) block).synthetic) {
        iter.remove();
      }
    }
    Collections.sort(blocks);
    backup = null;
    return outer;
  }
  
  /**
   * The first line of the set-up code of the loop whose prep instruction
   * (FORPREP, TFORPREP, or the entry JMP of a 5.2/5.3 generic for) is at
   * {@code prepLine}: the run of instructions before it that only write
   * registers at or above the loop base {@code base}. Those loads compute
   * the loop header's values, so writes they make to a register that also
   * holds a longer-lived variable (a stripped function's captured register
   * reused as loop state) are not assignments to that variable.
   */
  private int loopSetupStart(int prepLine, int base) {
    int line = prepLine;
    while(line - 1 >= 1 && code.writesOnlyAtOrAbove(line - 1, base)) {
      line--;
    }
    return line;
  }
  
  /** Whether the opcode is a conditional skip (always followed by a JMP). */
  private static boolean isConditionalOp(Op op) {
    if(op == null) return false;
    switch(op) {
      case EQ:
      case LT:
      case LE:
      case TEST:
      case TESTSET:
      case TEST50:
      case EQK:
      case EQI:
      case LTI:
      case LEI:
      case GTI:
      case GEI:
        return true;
      default:
        return false;
    }
  }
  
  /**
   * Whether a declaration ending at {@code end} is scoped by {@code block}.
   * A block whose captured locals must be closed ends with a CLOSE (5.0/5.1,
   * 5.4) or a close-JMP (5.2/5.3: JMP with A != 0 to the next instruction);
   * luac retires the locals just before emitting it, so their debug scope
   * stops one line short of the block's.
   */
  private boolean scopeEndMatches(Block block, int end) {
    int se = block.scopeEnd();
    if(se == end) return true;
    if(se - 1 == end && se >= 1 && se <= length) {
      Op op = code.op(se);
      if(op == Op.CLOSE) return true;
      if(closeJump && op == Op.JMP && code.A(se) != 0) return true;
    }
    // A 5.2/5.3 repeat-until whose body has captured locals: the exit path's
    // no-op close-JMP sits just after the loop, and the locals' debug scope
    // extends through it.
    if(se + 1 == end && closeJump && end >= 1 && end <= length && code.op(end) == Op.JMP
        && code.A(end) != 0 && code.offset(end) == 0) {
      return true;
    }
    return false;
  }
  
  private int breakTarget(int line) {
    int tline = Integer.MAX_VALUE;
    for(Block block : blocks) {
      if(block.breakable() && block.contains(line)) {
        tline = Math.min(tline, block.end);
      }
    }
    if(tline == Integer.MAX_VALUE) return -1;
    return tline;
  }
  
  private Block enclosingBlock(int line) {
    //Assumes the outer block is first
    Block outer = blocks.get(0);
    Block enclosing = outer;
    for(int i = 1; i < blocks.size(); i++) {
      Block next = blocks.get(i);
      if(next.isContainer() && enclosing.contains(next) && next.contains(line) && !next.loopRedirectAdjustment) {
        enclosing = next;
      }
    }
    return enclosing;
  }
  
  private Block enclosingBlock(Block block) {
    //Assumes the outer block is first
    Block outer = blocks.get(0);
    Block enclosing = outer;
    for(int i = 1; i < blocks.size(); i++) {
      Block next = blocks.get(i);
      if(next == block) continue;
      if(next.contains(block) && enclosing.contains(next)) {
        enclosing = next;
      }
    }
    return enclosing;
  }
  
  private Block enclosingBreakableBlock(int line) {
    Block outer = blocks.get(0);
    Block enclosing = outer;
    for(int i = 1; i < blocks.size(); i++) {
      Block next = blocks.get(i);
      if(enclosing.contains(next) && next.contains(line) && next.breakable() && !next.loopRedirectAdjustment) {
        enclosing = next;
      }
    }
    return enclosing == outer ? null : enclosing;
  }
  
  /**
   * Reconstructs a 5.2-style collapsed {@code if cond then break end}: luac's
   * jump-to-jump optimization deletes the separate break JMP, leaving the
   * condition jump itself targeting the loop exit with inverted sense, so no
   * instruction remains for the JMP handler to mark as a break. Synthesizes
   * an inverted, empty if holding a synthetic {@link Break}. Both blocks must
   * pop at a non-skipped line or processSequence drops their statements, so
   * they sit just before the first line that stays real; the loop's closing
   * jump ({@code breakTarget - 1}) is treated as skipped because the
   * enclosing while may only mark it later.
   */
  private void addCollapsedBreak(Branch cond, int breakTarget, boolean[] isBreak, boolean[] syntheticBreak, Stack<Branch> backup) {
    int at = cond.begin;
    while(at <= length && (skip[at] || at == breakTarget - 1)) at++;
    Branch inverted = cond.invert();
    inverted.begin = at;
    inverted.end = at;
    if(!isBreak[at - 1]) {
      isBreak[at - 1] = true;
      Break synthesized = new Break(function, at - 1, breakTarget);
      synthesized.synthetic = true;
      blocks.add(synthesized);
    }
    blocks.add(new IfThenEndBlock(function, inverted, backup, r));
  }

  /** Whether the JMP at {@code line} can never execute. */
  private boolean isDeadJump(int line) {
    if(code.op(line) != Op.JMP || line < 2 || jumpTarget[line]) return false;
    switch(code.op(line - 1)) {
      case JMP:
        // Both a failed condition and the end of a 5.0/5.1 generic for
        // skip the JMP that follows them.
        return line < 3 || !isConditionalOp(code.op(line - 2)) && code.op(line - 2) != Op.TFORLOOP;
      case RETURN:
      case RETURN0:
      case RETURN1:
        return true;
      default:
        return false;
    }
  }

  /**
   * Whether the JMP at {@code line} goes to the head of the enclosing while
   * loop with nothing but dead jumps left in its body.
   */
  private boolean isFinalContinue(int line) {
    int target = line + 1 + code.offset(line);
    Block enclosing = enclosingBreakableBlock(line);
    if(enclosing == null || !enclosing.isUnprotected() || enclosing.getLoopback() != target) return false;
    for(int l = line + 1; l < enclosing.end - 1; l++) {
      if(!isDeadJump(l)) return false;
    }
    return true;
  }

  /**
   * Whether {@code line} is one of the dead jumps after such a JMP, in the
   * same loop. (The JMP may also be what closes an inner loop; a break right
   * after that is unreachable only because the inner loop's exit was threaded
   * through it, and still belongs to the outer loop.)
   */
  private boolean isAfterFinalContinue(int line) {
    int l = line;
    while(isDeadJump(l) && code.offset(l) >= 0) l--;
    return l < line && code.op(l) == Op.JMP && isFinalContinue(l)
      && line < enclosingBreakableBlock(l).end - 1;
  }

  /**
   * Whether an unconditional jump at or after {@code line} goes back to
   * {@code target}. (A conditional one closes a repeat loop, whose body's
   * jumps are never threaded to its head.)
   */
  private boolean hasLaterBackJump(int line, int target) {
    for(int l = line; l <= length; l++) {
      if(code.op(l) == Op.JMP && l + 1 + code.offset(l) == target && !isConditionalOp(code.op(l - 1))) {
        return true;
      }
    }
    return false;
  }

  private Block enclosingUnprotectedBlock(int line) {
    //Assumes the outer block is first
    Block outer = blocks.get(0);
    Block enclosing = outer;
    for(int i = 1; i < blocks.size(); i++) {
      Block next = blocks.get(i);
      if(enclosing.contains(next) && next.contains(line) && next.isUnprotected() && !next.loopRedirectAdjustment) {
        enclosing = next;
      }
    }
    return enclosing == outer ? null : enclosing;
  }
  
  private static Stack<Branch> backup;
  
  /**
   * The target of the JMP that follows a conditional at {@code jmpLine}.
   *
   * Sees through the exit fix-up luac 5.4 emits for a repeat-until whose
   * body has captured locals (lparser.c repeatstat): instead of the
   * condition jumping straight back to the loop start, the layout is
   * <pre>
   *   cond; JMP -> L2          -- repeat (condition false)
   *   CLOSE; JMP -> exit       -- fall through: leave the loop
   *   L2: CLOSE; JMP -> start  -- close the body's upvalues, then repeat
   * </pre>
   * Reporting the loop start as the condition's target lets the ordinary
   * backward-jump rule build the RepeatBlock; the two JMPs of the fix-up are
   * then skipped so they are not mistaken for a break and an infinite loop.
   */
  private int conditionTarget(int jmpLine) {
    int tline = jmpLine + 1 + code.offset(jmpLine);
    if(kflag && tline >= 3 && tline + 1 <= length
        && code.op(tline) == Op.CLOSE
        && code.op(tline + 1) == Op.JMP && code.offset(tline + 1) < 0
        && code.op(tline - 1) == Op.JMP && code.offset(tline - 1) == 2
        && code.op(tline - 2) == Op.CLOSE) {
      skip[tline - 1] = true;
      skip[tline + 1] = true;
      return tline + 2 + code.offset(tline + 1);
    }
    return tline;
  }
  
  /**
   * Pushes a comparison node, first checking whether its jump lands on the
   * boolean-materializing pair of a compare-and-set ({@code x = a < b}).
   */
  private void pushCompare(Stack<Branch> stack, Branch node) {
    stack.push(node);
    if(node.end >= 1 && node.end <= length && code.isLoadBool(node.end)) {
      if(code.isLoadBoolSkip(node.end)) {
        node.isCompareSet = true;
        node.setTarget = code.A(node.end);
      } else if(node.end - 1 >= 1 && code.isLoadBool(node.end - 1)) {
        if(code.isLoadBoolSkip(node.end - 1)) {
          node.isCompareSet = true;
          node.setTarget = code.A(node.end);
        }
      }
    }
  }
  
  public Branch popCondition(Stack<Branch> stack) {
    Branch branch = stack.pop();
    if(backup != null) backup.push(branch);
    if(branch instanceof TestSetNode) {
      throw new IllegalStateException();
    }
    int begin = branch.begin;
    if(code.op(branch.begin) == Op.JMP) {
      begin += 1 + code.offset(branch.begin);
    }
    while(!stack.isEmpty()) {
      Branch next = stack.peek();
      if(next instanceof TestSetNode) break;
      if(next.end == begin) {
        branch = new OrBranch(popCondition(stack).invert(), branch);
      } else if(next.end == branch.end) {
        branch = new AndBranch(popCondition(stack), branch);
      } else {
        break;
      }
    }
    return branch;
  }
  
  public Branch popSetCondition(Stack<Branch> stack, int assignEnd, int target) {
    //System.err.println("assign end " + assignEnd);
    stack.push(new AssignNode(assignEnd - 1, assignEnd, assignEnd));
    //Invert argument doesn't matter because begin == end
    Branch rtn = _helper_popSetCondition(stack, false, assignEnd, target);
    return rtn;
  }
  
  public Branch popCompareSetCondition(Stack<Branch> stack, int assignEnd, int target) {
    Branch top = stack.pop();
    boolean invert = false;
    if(!code.loadBoolValue(top.begin)) invert = true;//top = top.invert();
    top.begin = assignEnd;
    top.end = assignEnd;
    stack.push(top);
    //stack.pop();
    //stack.push(new AssignNode(assignEnd - 1, assignEnd, assignEnd));
    //Invert argument doesn't matter because begin == end
    Branch rtn = _helper_popSetCondition(stack, invert, assignEnd, target);
    return rtn;
  }
  
  private int _adjustLine(int line, int target) {
    int testline = line;
    while(testline >= 1 && code.isLoadBool(testline) && (target == -1 || code.A(testline) == target)) {
      testline--;
    }
    if(testline == line) {
      return testline;
    }
    testline++;
    if(code.isLoadBoolSkip(testline)) {
      return testline + 2;
    } else {
      return testline + 1;
    }
  }
  
  private Branch _helper_popSetCondition(Stack<Branch> stack, boolean invert, int assignEnd, int target) {
    Branch branch = stack.pop();
    int begin = branch.begin;
    int end = branch.end;
    //System.err.println(stack.size());
    //System.err.println("_helper_popSetCondition; count: " + count);
    //System.err.println("_helper_popSetCondition; begin: " + begin);
    //System.err.println("_helper_popSetCondition; end:   " + end);
    if(invert) {
      branch = branch.invert();
    }
    begin = _adjustLine(begin, target);
    end = _adjustLine(end, target);
    //System.err.println("_helper_popSetCondition; begin_adj: " + begin);
    //System.err.println("_helper_popSetCondition; end_adj:   " + end);
    //if(count >= 2) System.exit(1);
    int btarget = branch.setTarget;
    while(!stack.isEmpty()) {
      Branch next = stack.peek();
      //System.err.println("_helper_popSetCondition; next begin: " + next.begin);
      //System.err.println("_helper_popSetCondition; next end:   " + next.end);
      boolean ninvert;
      int nend = next.end;
      if(nend >= 1 && nend <= length && code.isLoadBool(nend) && (target == -1 || code.A(nend) == target)) {
        ninvert = code.loadBoolValue(nend);
        nend = _adjustLine(nend, target);
      } else if(next instanceof TestSetNode) {
        TestSetNode node = (TestSetNode) next;
        ninvert = node.invert;
      } else if(next instanceof TestNode) {
        TestNode node = (TestNode) next;
        ninvert = node.invert;
      } else {
        ninvert = false;
        if(nend >= assignEnd) {
          //System.err.println("break");
          break;
        }
      }
      int addr;
      if(ninvert == invert) {
        addr = end;
      } else {
        addr = begin;
      }
      
      //System.err.println(" addr: " + addr + "(" + begin + ", " + end + ")");
      //System.err.println(" nend: " + nend);
      //System.err.println(" ninv: " + ninvert);
      //System.err.println("-------------");
      //System.exit(0);
      
      if(addr == nend) {
        if(addr != nend) ninvert = !ninvert;
        if(ninvert) {
          branch = new OrBranch(_helper_popSetCondition(stack, ninvert, assignEnd, target), branch);
        } else {
          branch = new AndBranch(_helper_popSetCondition(stack, ninvert, assignEnd, target), branch);
        }
        branch.end = nend;
      } else {
        if(!(branch instanceof TestSetNode)) {
          stack.push(branch);
          branch = popCondition(stack);
        }
        //System.out.println("--break");
        break;
      }
    }
    branch.isSet = true;
    branch.setTarget = btarget;
    return branch;
  }
  
  private boolean isStatement(int line) {
    return isStatement(line, -1);
  }
  
  private boolean isStatement(int line, int testRegister) {
    switch(code.op(line)) {
      case MOVE:
      case LOADK:
      case LOADKX:
      case LOADI:
      case LOADF:
      case LOADBOOL:
      case LOADFALSE:
      case LFALSESKIP:
      case LOADTRUE:
      case GETUPVAL:
      case GETTABUP:
      case GETGLOBAL:
      case GETTABLE:
      case GETI:
      case GETFIELD:
      case NEWTABLE:
      case NEWTABLE50:
      case ADDI:
      case ADDK:
      case SUBK:
      case MULK:
      case MODK:
      case POWK:
      case DIVK:
      case IDIVK:
      case BANDK:
      case BORK:
      case BXORK:
      case SHRI:
      case SHLI:
      case ADD:
      case SUB:
      case MUL:
      case DIV:
      case MOD:
      case POW:
      case UNM:
      case NOT:
      case LEN:
      case IDIV:
      case BAND:
      case BOR:
      case BXOR:
      case SHL:
      case SHR:
      case BNOT:
      case CONCAT:
      case CLOSURE:
        return r.isLocal(code.A(line), line) || code.A(line) == testRegister;
      case LOADNIL:
        for(int register = code.A(line); register <= code.B(line); register++) {
          if(r.isLocal(register, line)) {
            return true;
          }
        }
        return false;
      case SETGLOBAL:
      case SETUPVAL:
      case SETTABUP:
      case SETTABLE:
      case SETI:
      case SETFIELD:
      case JMP:
      case TAILCALL:
      case RETURN:
      case RETURN0:
      case RETURN1:
      case FORLOOP:
      case FORPREP:
      case TFORPREP:
      case TFORCALL:
      case TFORLOOP:
      case CLOSE:
      case TBC:
        return true;
      case SELF:
        return r.isLocal(code.A(line), line) || r.isLocal(code.A(line) + 1, line);
      case EQ:
      case LT:
      case LE:
      case EQK:
      case EQI:
      case LTI:
      case LEI:
      case GTI:
      case GEI:
      case TEST:
      case TESTSET:
      case TEST50:
      case SETLIST:
      case SETLISTO:
      case SETLIST50:
      case MMBIN:
      case MMBINI:
      case MMBINK:
      case EXTRAARG:
      case VARARGPREP:
        return false;
      case CALL: {
        int a = code.A(line);
        int c = code.C(line);
        if(c == 1) {
          return true;
        }
        if(c == 0) c = registers - a + 1;
        for(int register = a; register < a + c - 1; register++) {
          if(r.isLocal(register, line)) {
            return true;
          }
        }
        return (c == 2 && a == testRegister);
      }
      case VARARG: {
        int a = code.A(line);
        int b = kflag ? code.C(line) : code.B(line);
        if(b == 0) b = registers - a + 1;
        for(int register = a; register < a + b - 1; register++) {
          if(r.isLocal(register, line)) {
            return true;
          }
        }
        return false;
      }
      default:
        throw new IllegalStateException("Illegal opcode: " + code.op(line));
    }
  }
  
  /**
   * Returns the single register assigned to at the line or
   * -1 if no register or multiple registers is/are assigned to.
   */
  private int getAssignment(int line) {
    switch(code.op(line)) {
      case MOVE:
      case LOADK:
      case LOADKX:
      case LOADI:
      case LOADF:
      case LOADBOOL:
      case LOADFALSE:
      case LFALSESKIP:
      case LOADTRUE:
      case GETUPVAL:
      case GETTABUP:
      case GETGLOBAL:
      case GETTABLE:
      case GETI:
      case GETFIELD:
      case NEWTABLE:
      case NEWTABLE50:
      case ADDI:
      case ADDK:
      case SUBK:
      case MULK:
      case MODK:
      case POWK:
      case DIVK:
      case IDIVK:
      case BANDK:
      case BORK:
      case BXORK:
      case SHRI:
      case SHLI:
      case ADD:
      case SUB:
      case MUL:
      case DIV:
      case MOD:
      case POW:
      case UNM:
      case NOT:
      case LEN:
      case IDIV:
      case BAND:
      case BOR:
      case BXOR:
      case SHL:
      case SHR:
      case BNOT:
      case CONCAT:
      case CLOSURE:
        return code.A(line);
      case LOADNIL:
        if(code.A(line) == code.B(line)) {
          return code.A(line);
        } else {
          return -1;
        }
      case SETGLOBAL:
      case SETUPVAL:
      case SETTABUP:
      case SETTABLE:
      case SETI:
      case SETFIELD:
      case JMP:
      case TAILCALL:
      case RETURN:
      case RETURN0:
      case RETURN1:
      case FORLOOP:
      case FORPREP:
      case TFORPREP:
      case TFORCALL:
      case TFORLOOP:
      case CLOSE:
      case TBC:
        return -1;
      case SELF:
        return -1;
      case EQ:
      case LT:
      case LE:
      case EQK:
      case EQI:
      case LTI:
      case LEI:
      case GTI:
      case GEI:
      case TEST:
      case TESTSET:
      case TEST50:
      case SETLIST:
      case SETLIST50:
      case SETLISTO:
      case MMBIN:
      case MMBINI:
      case MMBINK:
      case EXTRAARG:
      case VARARGPREP:
        return -1;
      case CALL: {
        if(code.C(line) == 2) {
          return code.A(line);
        } else {
          return -1;
        }
      }
      case VARARG: {
        if((kflag ? code.C(line) : code.B(line)) == 2) {
          return code.A(line);
        } else {
          return -1;
        }
      }
      default:
        throw new IllegalStateException("Illegal opcode: " + code.op(line));
    }
  }
  
}
