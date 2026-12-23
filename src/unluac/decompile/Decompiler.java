package unluac.decompile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedList;
import java.util.List;

import unluac.Configuration;
import unluac.Version;
import unluac.decompile.analysis.ControlFlowGraph;
import unluac.decompile.block.Block;
import unluac.decompile.block.BooleanIndicator;
import unluac.decompile.block.CompareBlock;
import unluac.decompile.block.DoEndBlock;
import unluac.decompile.block.ElseEndBlock;
import unluac.decompile.block.ForBlock;
import unluac.decompile.block.OuterBlock;
import unluac.decompile.block.SetBlock;
import unluac.decompile.block.TForBlock;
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
    tforInternal = function.header.dialect.tforInternal;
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
      String eventOp = eventOperator(code.C(mm) - function.header.dialect.eventShift);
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
    outer = handleBranches();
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
    if(structurer.getProblem() != null) {
      out.println("-- unluac: " + structurer.getProblem());
    }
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
        int maximum = lastNil(line);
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

  private void findReverseTargets() {
    reverseTarget = new boolean[length + 1];
    Arrays.fill(reverseTarget, false);
    for(int line = 1; line <= length; line++) {
      if(code.op(line) == Op.JMP) {
        int target = line + 1 + code.offset(line);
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
        } else if(code.op(line) != Op.SETTABUP && r.isNewLocal(code.A(line), line - 1)) {
          return false; // the table is what the assignment declares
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
  private Structurer structurer;

  /**
   * The table stores that belong to a table constructor: those into a
   * temporary that still holds a new table.
   */
  private boolean[] findConstructorStores() {
    boolean[] stores = new boolean[length + 1];
    boolean[] isNewTable = new boolean[registers + 1];
    for(int line = 1; line <= length; line++) {
      int A = code.A(line);
      switch(code.op(line)) {
        case NEWTABLE:
        case NEWTABLE50:
          isNewTable[A] = true;
          break;
        case SETTABLE:
        case SETI:
        case SETFIELD:
          stores[line] = A < isNewTable.length && isNewTable[A] && !r.isLocal(A, line);
          break;
        case SELF:
        case LOADNIL:
        case CALL:
        case VARARG:
          // These write several registers, or all from A on.
          for(int register = A; register < isNewTable.length; register++) {
            isNewTable[register] = false;
          }
          break;
        default: {
          int register = getAssignment(line);
          if(register >= 0 && register < isNewTable.length) isNewTable[register] = false;
          break;
        }
      }
    }
    return stores;
  }
  
  /**
   * Finds the function's blocks. The scan here pairs up for loops and builds
   * the expressions that are compiled to jumps ({@code a and b},
   * {@code x = a < b}); the {@link Structurer} makes statements of the rest.
   */
  private OuterBlock handleBranches() {
    blocks = new ArrayList<Block>();
    OuterBlock outer = new OuterBlock(function, length);
    blocks.add(outer);
    structurer = new Structurer(function, code, r);
    ControlFlowGraph cfg = new ControlFlowGraph(function, code);
    boolean[] constructorStore = findConstructorStores();
    skip = new boolean[length + 1];
    Stack<Branch> stack = new Stack<Branch>();
    boolean reduce = false;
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
            stack.push(new TestNode(code.A(line), testFlag(line), line, line + 2, testTarget(line + 1, false)));
            skip[line + 1] = true;
            continue;
          case TESTSET:
            stack.push(new TestSetNode(code.A(line), code.B(line), testFlag(line), line, line + 2, testTarget(line + 1, true)));
            skip[line + 1] = true;            
            continue;
          case TEST50:
            if(code.A(line) == code.B(line)) {
              stack.push(new TestNode(code.A(line), code.C(line) != 0, line, line + 2, conditionTarget(line + 1)));
            } else {
              stack.push(new TestSetNode(code.A(line), code.B(line), code.C(line) != 0, line, line + 2, conditionTarget(line + 1)));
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
              structurer.addForLoop(line, tline, tline + 2);
              blocks.add(new TForBlock(function, line + 1, tline + 2, A, C, r));
            } else if(code.op(tline) == forTarget && !skip[tline]) {
              int A = code.A(tline);
              int setupStart = loopSetupStart(line, A);
              r.setInternalLoopVariable(A, tline, line + 1, setupStart); //TODO: end?
              r.setInternalLoopVariable(A + 1, tline, line + 1, setupStart);
              r.setInternalLoopVariable(A + 2, tline, line + 1, setupStart);
              skip[tline] = true;
              structurer.addForLoop(line, tline, tline + 1);
              blocks.add(new ForBlock(function, line + 1, tline + 1, A, r));
            } else if(isBooleanIndicator(line)) {
              /* This is the tail of a boolean set with a compare node and assign node */
              blocks.add(new BooleanIndicator(function, line));
            } else {
              structurer.addJump(line);
            }
            break;
          }
          case FORPREP: {
            reduce = true;
            structurer.addForLoop(line, line + 1 + code.offset(line), line + 2 + code.offset(line));
            blocks.add(new ForBlock(function, line + 1, line + 2 + code.offset(line), code.A(line), r));
            skip[line + 1 + code.offset(line)] = true;
            int setupStart = loopSetupStart(line, code.A(line));
            int stateEnd = line + 2 + code.offset(line);
            // (Here too, a modified 5.4 can end the scope after a CLOSE.)
            if(kflag && stateEnd <= length && code.op(stateEnd) == Op.CLOSE) stateEnd++;
            for(int i = 0; i < 3; i++) {
              r.setInternalLoopVariable(code.A(line) + i, line, stateEnd, setupStart);
            }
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
              // A modified 5.4 (see Dialect) has five, and ends their scope
              // after the CLOSE that follows the loop instead of before it.
              boolean closed = tforInternal > function.header.version.getTForInternalRegisters()
                  && tline + 2 <= length && code.op(tline + 2) == Op.CLOSE;
              for(int i = 0; i < tforInternal; i++) {
                r.setInternalLoopVariable(A + i, closed ? tline + 1 : tline, line + 1, setupStart);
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
            structurer.addForLoop(line, tline, tline + 2);
            blocks.add(new TForBlock(function, line + 1, tline + 2, A, C, r));
            break;
          }
          default:
            if(!cfg.isPhantom(line) && !constructorStore[line] && isStatement(line)) {
              structurer.addStatement(line);
              reduce = true;
            }
            break;
        }
      }

      if((line + 1) <= length && reverseTarget[line + 1]) {
        reduce = true;
      }
      // At the end of a value, what is left on the stack may belong to the value
      // of a larger expression that this one is a part of.
      boolean isValueEnd = false;
      if(!reduce) {
        for(int i = 0; i < stack.size(); i++) {
          if(stack.get(i) instanceof TestSetNode && stack.get(i).end == line + 1) isValueEnd = true;
        }
        // (The last test of an expression always leads to the end of it.)
        if(stack.size() > 1 && stack.peek() instanceof TestNode && stack.peek().end == line + 1
            && line + 1 <= length && !code.isLoadBool(line + 1)) {
          isValueEnd = true;
        }
        // (So does the pair of booleans that a comparison selects from.)
        if(stack.size() > 1 && line > 1 && code.isLoadBool(line) && code.isLoadBoolSkip(line - 1)
            && stack.peek().end <= line + 1) {
          isValueEnd = true;
        }
        reduce = isValueEnd;
      }
      if(stack.isEmpty()) {
        reduce = false;
      }
      if(reduce) {
        reduce = false;
        LinkedList<Block> values = new LinkedList<Block>();
        int[] lines = new int[stack.size()];
        for(int i = 0; i < lines.length; i++) {
          lines[i] = stack.get(i).line;
        }
        do {
          Branch cond;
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
          } else if(isBooleanIndicator(assignEnd - 3)) {
            if(stack.peek() instanceof TestNode) {
              TestNode node = (TestNode) stack.peek();
              if(node.test == code.A(assignEnd - 2)) {
                isAssignNode = true;
              }
            }
          } else if(isBooleanIndicator(assignEnd - 2)) {
            if(stack.peek() instanceof TestNode) {
              isAssignNode = true;
              assignEnd += 1;
            }
          } else if(isBooleanIndicator(assignEnd - 1)) {
            if(stack.peek() instanceof TestNode) {
              isAssignNode = true;
              assignEnd += 2;
            }
          } else if(assignEnd - 1 >= 1 && r.isLocal(getValueRegister(assignEnd - 1), assignEnd - 1) && assignEnd > stack.peek().line) {
            Declaration decl = r.getDeclaration(getValueRegister(assignEnd - 1), assignEnd - 1);
            if(decl.begin == assignEnd - 1 && decl.end > assignEnd - 1) {
              isAssignNode = true;
            }
          }
          if(!compareCorrect && assignEnd - 1 == stack.peek().begin && code.isLoadBoolSkip(stack.peek().begin)) {
            backup = null;
            int begin = stack.peek().begin;
            assignEnd = begin + 2;
            int target = code.A(begin);
            cond = popCompareSetCondition(stack, assignEnd, target);
            cond.setTarget = target;
            cond.end = assignEnd;
            cond.begin = begin;
          } else if(isAssignNode) {
            backup = null;
            int target = stack.peek().setTarget;
            int begin = stack.peek().begin;
            cond = popSetCondition(stack, assignEnd, target);
            cond.setTarget = target;
            cond.end = assignEnd;
            cond.begin = begin;
          } else {
            backup = new Stack<Branch>();
            cond = popCondition(stack);
          }
          if(cond.isSet) {
            boolean empty = cond.begin == cond.end;
            if(isBooleanIndicator(cond.begin)) {
              empty = true;
            }
            structurer.addValue(lines[stack.size()], cond.end);
            values.addFirst(new SetBlock(function, cond, cond.setTarget, line, cond.begin, cond.end, empty, r));
          } else if(code.isLoadBoolSkip(cond.begin)) {
            int begin = cond.begin;
            int target = code.A(begin);
            if(!code.loadBoolValue(begin)) {
              cond = cond.invert();
            }
            structurer.addValue(lines[stack.size()], begin + 2);
            values.addFirst(new CompareBlock(function, begin, begin + 2, target, cond));
          } else {
            while(!backup.isEmpty()) {
              structurer.addCondition(backup.pop());
            }
          }
        } while(!stack.isEmpty() && !(isValueEnd && stack.peek().end > line + 1));
        blocks.addAll(values);
      }
    }
    if(!function.stripped) {
      for(Declaration decl : declList) {
        structurer.addScopeEnd(decl.end);
      }
    }
    blocks.addAll(structurer.structure());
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
          // The range of a variable inferred from its uses can end inside a
          // later block, such as the first branch of an if-else; a do..end
          // can't, and the variable may as well stay visible after its last use.
          boolean crosses = block.begin > decl.begin && block.begin <= decl.end && block.end > decl.end + 1;
          boolean splitsElse = block instanceof ElseEndBlock && block.begin == decl.end + 1;
          if(crosses || splitsElse) {
            needsDoEnd = false;
            break;
          }
        }
        if(needsDoEnd && decl.activityLimit >= 0) {
          // (An inferred variable that is never used needs no block, nor can a
          // block end while a variable declared in it is still in use.)
          // A condition that uses it is printed by the statement after it.
          needsDoEnd = decl.begin < decl.end && !code.isConditional(decl.end)
            && !(decl.end > 1 && code.isConditional(decl.end - 1));
          for(Declaration other : declList) {
            if(other != decl && !other.forLoop && !other.forLoopExplicit
                && other.begin >= decl.begin && other.begin <= decl.end && other.end > decl.end) {
              needsDoEnd = false;
              break;
            }
          }
        }
        if(needsDoEnd) {
          //Without accounting for the order of declarations, we might
          //create another do..end block later that would eliminate the
          //need for this one. But order of decls should fix this.
          int begin = decl.begin;
          for(Block block : blocks) {
            // The assignment is made at the end of its value's block.
            if(!block.isContainer() && block.contains(decl.begin) && block.end <= decl.end + 1) {
              begin = Math.min(begin, block.begin);
            }
          }
          blocks.add(new DoEndBlock(function, begin, decl.end + 1));
        }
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
      if(code.op(line - 1) == Op.JMP) {
        // One that does not lead to the loop is a statement before it.
        int target = conditionTarget(line - 1);
        if(target < line || target > prepLine) break;
      }
      line--;
    }
    return line;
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
    // close-JMP sits just after the loop, and the locals' debug scope extends
    // through it. (It is a no-op unless it was merged with a jump after it.)
    if(se + 1 == end && closeJump && end >= 1 && end <= length && code.op(end) == Op.JMP
        && code.A(end) != 0) {
      return true;
    }
    return false;
  }
  
  /** Collects the nodes that {@link #popCondition} takes off its stack. */
  private Stack<Branch> backup;
  
  /** The target of the JMP that follows a conditional at {@code jmpLine}. */
  private int conditionTarget(int jmpLine) {
    return jmpLine + 1 + code.offset(jmpLine);
  }

  /**
   * The same for a TEST or TESTSET, which may be part of an expression like
   * {@code x = a and b}. Its jump goes to the end of the expression, but if
   * another jump follows there, luac 5.4 makes it go to that one's target.
   */
  private int testTarget(int jmpLine, boolean isValue) {
    int target = conditionTarget(jmpLine);
    if(!kflag) return target;
    int innerEnd = 0;
    for(int line = jmpLine + 1; line <= length && line != target; line++) {
      if(code.op(line) == Op.JMP) {
        if(code.isConditional(line - 1)) {
          if(finalTarget(line) != finalTarget(target)) innerEnd = Math.max(innerEnd, conditionTarget(line));
          continue;
        }
        if(isBooleanIndicator(line)) continue;
        // (If something in between skips this jump, it belongs to an if-else.)
        boolean isEnd = finalTarget(line) == finalTarget(target) && innerEnd <= line
          && (isValue || line - 1 > jmpLine && getAssignment(line - 1) == code.A(jmpLine - 1));
        return isEnd ? line : target;
      }
      if(!isValue && isStatement(line) && getAssignment(line) != code.A(jmpLine - 1)) break;
    }
    return target;
  }

  /** Where control that reaches {@code line} ends up after following jumps. */
  private int finalTarget(int line) {
    // (luac follows no more than 100 jumps, as they may be circular.)
    for(int i = 0; i < 100 && line <= length && code.op(line) == Op.JMP; i++) {
      line += 1 + code.offset(line);
    }
    return line;
  }

  /**
   * Whether this is the JMP that skips the two boolean loads at the end of an
   * expression like {@code a < b and c}. In 5.4 it may lead further, see
   * {@link #testTarget}.
   */
  public boolean isBooleanIndicator(int line) {
    if(line < 1 || line >= length || code.op(line) != Op.JMP || !code.isLoadBoolSkip(line + 1)) return false;
    return code.offset(line) == 2 || kflag && line > 1 && !code.isConditional(line - 1);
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
        // A comparison that skips this operand, to the one after it.
        if(branch instanceof TestSetNode && nend == begin) ninvert = !invert;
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
        // (A test that leads to the end selects its operand as the value, so it
        // can't be a part of this operand's condition.)
        boolean isOperand = next instanceof TestNode && next.end == assignEnd;
        if(!(branch instanceof TestSetNode) && !isOperand) {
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
  
  /** The last register that the LOADNIL at {@code line} sets. */
  private int lastNil(int line) {
    return function.header.version.usesOldLoadNilEncoding() ? code.B(line) : code.A(line) + code.B(line);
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
        for(int register = code.A(line); register <= lastNil(line); register++) {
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
  /**
   * The register that holds the value completed at {@code line}, or -1. Like
   * {@link #getAssignment}, but the last instruction of a value may only add
   * to it: a store in a table constructor, or what follows a NEWTABLE
   * (EXTRAARG) or an arithmetic instruction (MMBIN) in 5.4.
   */
  private int getValueRegister(int line) {
    while(line > 1 && isSuffix(line)) line--;
    if(code.isTableStore(line)) {
      int table = code.A(line);
      for(int l = line - 1; l >= 1; l--) {
        Op op = code.op(l);
        if((op == Op.NEWTABLE || op == Op.NEWTABLE50) && code.A(l) == table) return table;
        if(!code.isTableStore(l) && !code.writesOnlyAtOrAbove(l, table + 1)) break;
      }
      return -1;
    }
    return getAssignment(line);
  }

  private boolean isSuffix(int line) {
    Op op = code.op(line);
    return op == Op.EXTRAARG || op == Op.MMBIN || op == Op.MMBINI || op == Op.MMBINK;
  }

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
        return lastNil(line) == code.A(line) ? code.A(line) : -1;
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
