package unluac.decompile;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.IntPredicate;

import unluac.Version;
import unluac.decompile.block.AlwaysLoop;
import unluac.decompile.block.Block;
import unluac.decompile.block.Break;
import unluac.decompile.block.ElseEndBlock;
import unluac.decompile.block.Goto;
import unluac.decompile.block.IfThenElseBlock;
import unluac.decompile.block.IfThenEndBlock;
import unluac.decompile.block.Label;
import unluac.decompile.block.RepeatBlock;
import unluac.decompile.block.WhileBlock;
import unluac.decompile.branch.AndBranch;
import unluac.decompile.branch.Branch;
import unluac.decompile.branch.OrBranch;
import unluac.decompile.branch.TrueNode;
import unluac.parse.LFunction;
import unluac.util.Stack;

/**
 * Recovers while/repeat loops, ifs and breaks from a function's jumps.
 *
 * luac lays every block out as one contiguous range of lines, so structuring
 * is parsing: a range is a sequence of plain lines, loops, ifs and breaks,
 * whose bodies are ranges again. What obscures this is that luac retargets a
 * jump that lands on another jump. Hence no jump is judged by the line it
 * names but by where it finally arrives (see {@link #canon}): leaving a block
 * through its end, continuing the loop around it and jumping there directly
 * are the same edge of the control flow graph.
 *
 * A range is only accepted if every jump in it arrives where the source
 * written for it would go; so whatever is accepted behaves like the bytecode.
 * Often several readings do ({@code while c do} is also
 * {@code while true do if not c then break end}). Each has a cost, the number
 * of instructions luac would not have emitted for it, and the cheapest wins;
 * among equals, the one tried first.
 */
class Structurer {

  /** Where the jumps of a loop's body can go, other than to a statement in it. */
  private static class Loop {
    final int breakTarget;
    /** Where the end of the body leads, if a goto may go there; or -1. */
    final int continueTarget;
    /** The lines [closeBegin, end) are the CLOSEs at the end of the body, which such a goto may lead to. */
    final int closeBegin;
    final int end;
    /** The enclosing loop, if a goto may continue that one instead; or null. */
    final Loop outer;
    /** The name of the label at the end of the body, once there is a goto. */
    String label;

    Loop(int breakTarget, int continueTarget, int closeBegin, int end, Loop outer) {
      this.breakTarget = breakTarget;
      this.continueTarget = continueTarget;
      this.closeBegin = closeBegin;
      this.end = end;
      this.outer = outer;
    }

    @Override
    public boolean equals(Object other) {
      if(!(other instanceof Loop)) return false;
      Loop loop = (Loop) other;
      return breakTarget == loop.breakTarget && continueTarget == loop.continueTarget
        && closeBegin == loop.closeBegin && end == loop.end && (outer == null ? loop.outer == null : outer.equals(loop.outer));
    }

    @Override
    public int hashCode() {
      return 31 * (31 * breakTarget + continueTarget) + (outer == null ? 0 : outer.hashCode());
    }
  }

  /** The context outside of any loop. */
  private static final Loop NO_LOOP = new Loop(-1, -1, -1, -1, null);
  /** Cost of a goto. It explains its jump, but is a last resort. */
  private static final int GOTO = 3;
  /** Cost of a jump that is left out. */
  private static final int IGNORED_JUMP = 1000;

  /** A statement and the line to go on from after it. */
  private static class Shape {
    final int cost;
    final int resume;
    /** Whether the resume line is where the statement's own jumps arrive. */
    final boolean joins;
    /** Creates the statement's blocks, outer ones first; may be null. */
    final Emitter emitter;

    Shape(int cost, int resume, boolean joins, Emitter emitter) {
      this.cost = cost;
      this.resume = resume;
      this.joins = joins;
      this.emitter = emitter;
    }
  }

  private interface Emitter {
    void emit(List<Block> blocks);
  }

  /** A parsed range. */
  private static class Sequence {
    final List<Shape> shapes;
    final int cost;
    /** The remainder, where that had to be parsed separately. */
    final Sequence rest;

    Sequence(List<Shape> shapes, int cost, Sequence rest) {
      this.shapes = shapes;
      this.cost = cost;
      this.rest = rest;
    }

    void emit(List<Block> blocks) {
      for(Sequence s = this; s != null; s = s.rest) {
        for(Shape shape : s.shapes) {
          if(shape.emitter != null) shape.emitter.emit(blocks);
        }
      }
    }
  }

  /** Marks a range that cannot be parsed. */
  private static final Sequence FAILURE = new Sequence(null, 0, null);

  private final LFunction function;
  private final Code code;
  private final Registers r;
  private final int length;
  private final boolean closeJump;
  /** Lua 5.2+ compiles {@code if c then break end} to a single jump. */
  private final boolean collapsesBreaks;
  /** Lua 5.4; see {@link #closingRepeatLoop}. */
  private final boolean closesRepeats;
  /** Lua 5.0 puts a while loop's condition behind its body. */
  private final boolean conditionLast;

  /** Lines that begin or complete a statement. */
  private final boolean[] statement;
  /** Unconditional jumps between statements. */
  private final boolean[] jump;
  /** For the first line of a for loop: its closing instruction, and the line after it. */
  private final int[] forEnd;
  private final int[] forAfter;
  private final boolean[] scopeEnd;
  /** For lines within an expression that is computed with jumps: its end. */
  private final int[] valueEnd;
  private final List<Branch> conditions = new ArrayList<Branch>();

  private String problem;
  /** Whether to use {@code goto continue}. */
  private boolean allowGoto;
  private final Map<Loop, Loop> loops = new HashMap<Loop, Loop>();
  private int labels = 0;
  /** Whether to accept, at a high cost, jumps that no statement explains. */
  private boolean lenient;

  // Computed by prepare():
  private Branch[] nodes;
  /** Index of the first node at or after each line. */
  private int[] nodeFrom;
  /** Number of statement lines before each line. */
  private int[] statementsBefore;
  private int[] canon;
  /** The jumps that name each line, in order. */
  private List<List<Integer>> sources;
  /** The unconditional jumps that arrive at each line, in order. */
  private List<List<Integer>> jumpsArriving;
  private final Map<Long, Map<Loop, Sequence>> memo = new HashMap<Long, Map<Loop, Sequence>>();

  Structurer(LFunction function, Code code, Registers r) {
    this.function = function;
    this.code = code;
    this.r = r;
    Version version = function.header.version;
    length = code.length();
    closeJump = version.usesCloseJump();
    closesRepeats = version.usesConstantFlag();
    collapsesBreaks = closeJump || version.usesConstantFlag();
    conditionLast = version == Version.LUA50;
    statement = new boolean[length + 2];
    jump = new boolean[length + 2];
    forEnd = new int[length + 2];
    forAfter = new int[length + 2];
    scopeEnd = new boolean[length + 2];
    valueEnd = new int[length + 2];
  }

  // ==== Input ====

  void addStatement(int line) {
    statement[line] = true;
  }

  void addJump(int line) {
    jump[line] = true;
    statement[line] = true;
  }

  /** A for loop entered at {@code line}, with its body starting right after. */
  void addForLoop(int line, int end, int after) {
    forEnd[line] = end;
    forAfter[line] = after;
    statement[line] = true;
    for(int l = end; l < after; l++) {
      statement[l] = true;
    }
  }

  /** A comparison or test, followed by its jump, that decides control flow. */
  void addCondition(Branch node) {
    conditions.add(node);
  }

  /** The last line where a variable is in scope, according to debug info. */
  void addScopeEnd(int line) {
    scopeEnd[line] = true;
  }

  /** An expression in [begin, end) that is computed with jumps. */
  void addValue(int begin, int end) {
    for(int line = begin; line < end; line++) {
      valueEnd[line] = Math.max(valueEnd[line], end);
    }
  }

  // ==== Structuring ====

  List<Block> structure() {
    List<Block> blocks = new ArrayList<Block>();
    prepare(blocks);
    Sequence body = parseFunction();
    if(body == FAILURE) {
      // A stripped function's variables are guesswork. A wrong one can put a
      // declaration in the middle of a condition.
      problem = "a condition in this function may be out of order with the statements before it";
      countStatements(line -> jump[line] || forEnd[line] != 0);
      body = parseFunction();
    }
    if(body == FAILURE) {
      problem = "this function has jumps that could not be expressed (goto?), so it is NOT equivalent to the original";
      lenient = true;
      body = parseFunction();
    }
    if(body == FAILURE) {
      throw new IllegalStateException("control flow could not be structured");
    }
    body.emit(blocks);
    return blocks;
  }

  private Sequence parseFunction() {
    allowGoto = false;
    memo.clear();
    Sequence body = parse(1, length + 1, NO_LOOP);
    if(body == FAILURE && collapsesBreaks) { // the same versions have goto
      allowGoto = true;
      memo.clear();
      body = parse(1, length + 1, NO_LOOP);
    }
    return body;
  }

  /** The context of a loop's body that ends at {@code end}. */
  private Loop loop(int exit, int end, Loop outer) {
    int close = end;
    while(close > 1 && code.op(close - 1) == Op.CLOSE) close--;
    Loop loop = allowGoto ? new Loop(canon[exit], canon[end], close, end, outer)
      : new Loop(canon[exit], -1, -1, -1, null);
    // Parses are shared between equal contexts, so their label has to be too.
    Loop known = loops.putIfAbsent(loop, loop);
    return known == null ? loop : known;
  }

  /** The loop around some code that a jump arriving at {@code target} continues, or null. */
  private static Loop continuedLoop(int target, Loop loop) {
    while(loop != null && loop.continueTarget != target
        && !(loop.closeBegin <= target && target < loop.end)) loop = loop.outer;
    return loop == null || loop.continueTarget == -1 ? null : loop;
  }

  private Goto makeGoto(int line, Loop loop) {
    if(loop.label == null) {
      labels++;
      loop.label = labels == 1 ? "continue" : "continue_" + labels;
    }
    return new Goto(function, line, loop.label);
  }

  /** Emits a loop's body, and the label at its end if something goes there. */
  private void emitBody(Sequence body, int end, Loop loop, List<Block> blocks) {
    body.emit(blocks);
    if(loop.label != null) {
      blocks.add(new Label(function, end, loop.label));
      loop.label = null;
    }
  }

  /** What is wrong with the result of {@link #structure()}, or null. */
  String getProblem() {
    return problem;
  }

  private void countStatements(IntPredicate isStatement) {
    statementsBefore = new int[length + 3];
    for(int line = 1; line <= length + 1; line++) {
      statementsBefore[line + 1] = statementsBefore[line] + (isStatement.test(line) ? 1 : 0);
    }
  }

  private void prepare(List<Block> blocks) {
    countStatements(line -> statement[line]);
    Collections.sort(conditions, (a, b) -> Integer.compare(a.line, b.line));
    extractValues(blocks);
    nodes = conditions.toArray(new Branch[conditions.size()]);
    nodeFrom = new int[length + 2];
    int index = nodes.length;
    for(int line = length + 1; line >= 1; line--) {
      if(index > 0 && nodes[index - 1].line == line) index--;
      nodeFrom[line] = index;
    }
    canon = new int[length + 2];
    sources = new ArrayList<List<Integer>>(length + 2);
    jumpsArriving = new ArrayList<List<Integer>>(length + 2);
    for(int line = 0; line <= length + 1; line++) {
      sources.add(new ArrayList<Integer>(0));
      jumpsArriving.add(new ArrayList<Integer>(0));
    }
    for(int line = 1; line <= length + 1; line++) {
      canon[line] = findCanon(line);
      if(jump[line]) {
        sources.get(target(line)).add(line);
        jumpsArriving.get(canon[line]).add(line);
      } else if(nodeAt(line) != null) {
        sources.get(nodeAt(line).end).add(line + 1);
      }
    }
  }

  private int target(int jumpLine) {
    return jumpLine + 1 + code.offset(jumpLine);
  }

  /** Where control that reaches {@code line} ends up after following jumps. */
  private int findCanon(int line) {
    int slow = line;
    boolean step = false;
    while(jump[line]) {
      line = target(line);
      if(step) slow = target(slow);
      step = !step;
      if(line == slow && jump[line]) {
        // An empty endless loop. Its first line stands for all of it.
        int first = line;
        for(int l = target(line); l != line; l = target(l)) {
          first = Math.min(first, l);
        }
        return first;
      }
    }
    return line;
  }

  private Branch nodeAt(int line) {
    int index = nodeFrom[line];
    return index < nodes.length && nodes[index].line == line ? nodes[index] : null;
  }

  /** Whether there are only (parts of) expressions in [begin, end). */
  private boolean isExpression(int begin, int end) {
    return begin >= end || statementsBefore[end] == statementsBefore[begin];
  }

  /**
   * Tests that select a value rather than a path: {@code f(a and b)}. Either
   * they are inside of a larger such expression, or the lines they skip
   * compute a temporary and do nothing else, which no source statement would
   * do. They are settled here, leaving those that remain to be statements.
   */
  private void extractValues(List<Block> blocks) {
    boolean[] isTest = new boolean[length + 2];
    for(Branch node : conditions) {
      isTest[node.line] = true;
    }
    List<Block> values = new ArrayList<Block>();
    for(int i = conditions.size() - 1; i >= 0; i--) {
      Branch node = conditions.get(i);
      if(node.end <= node.begin || node.end > length + 1 || isTest[node.end - 2]
          || node.end > valueEnd[node.line] && !isExpression(node.begin, node.end)) continue;
      int first = i;
      while(first > 0 && isExpression(conditions.get(first - 1).begin, conditions.get(first).line)) {
        first--;
      }
      Condition condition = new Condition(conditions, first, i, false);
      Branch branch = condition.pop();
      Stack<Branch> operands = new Stack<Branch>();
      for(int j = condition.next + 1; j <= i; j++) {
        operands.push(conditions.get(j));
      }
      values.add(new IfThenEndBlock(function, branch, operands, r));
      conditions.subList(condition.next + 1, i + 1).clear();
      i = condition.next + 1;
    }
    Collections.reverse(values);
    blocks.addAll(values);
  }

  /** Joins consecutive tests into one condition, right to left. */
  private class Condition {
    final List<Branch> nodes;
    final int first;
    final boolean threaded;
    final int begin;
    /** The next test to the left that is not part of the condition yet. */
    int next;
    /** Whether a test was found to have no influence on the result. */
    boolean hasIdleTest = false;

    Condition(List<Branch> nodes, int first, int last, boolean threaded) {
      this.nodes = nodes;
      this.first = first;
      this.next = last;
      this.begin = nodes.get(last).begin;
      this.threaded = threaded;
    }

    Branch pop() {
      Branch branch = nodes.get(next--);
      int start = branch.begin;
      while(next >= first) {
        int end = nodes.get(next).end;
        boolean or;
        if(end == start) {
          or = true;
        } else if(end == branch.end) {
          or = false;
        } else if(threaded && start == begin && canon[end] == canon[start]) {
          // Only a statement can start with a jump, not the next operand.
          or = true;
        } else if(threaded && canon[end] == canon[branch.end]) {
          or = false;
        } else if(threaded && end == nodes.get(next).begin) {
          // In `(a or 1) and b`, the constant leaves a test of a that
          // continues with b either way.
          branch = new AndBranch(orTrue(pop()), branch);
          continue;
        } else if(threaded && start == begin && canon[branch.end] == canon[start]) {
          // The same at the end: `b and (a or 1)`
          int target = end;
          branch = new AndBranch(pop(), orTrue(branch));
          branch.end = target;
          continue;
        } else {
          break;
        }
        Branch left = pop();
        branch = or ? new OrBranch(left.invert(), branch) : new AndBranch(left, branch);
      }
      return branch;
    }

    private Branch orTrue(Branch branch) {
      hasIdleTest = true;
      return new OrBranch(branch, new TrueNode(-1, true, branch.line, branch.begin, branch.end));
    }
  }

  /** The tests [first, last] as one condition, or null if they are not. */
  private Branch join(int first, int last, boolean allowIdleTests) {
    Condition condition = new Condition(Arrays.asList(nodes), first, last, true);
    Branch branch = condition.pop();
    return condition.next < first && (allowIdleTests || !condition.hasIdleTest) ? branch : null;
  }

  /** Whether test {@code i + 1} may belong to the same condition as {@code i}. */
  private boolean isContinued(int i, int end) {
    if(i + 1 >= nodes.length || nodes[i + 1].line >= end) return false;
    int from = nodes[i].begin;
    int to = nodes[i + 1].line;
    if(!isExpression(from, to)) return false;
    for(int line = from; line <= to; line++) {
      if(isLoopHead(line, length + 1)) return false;
    }
    return true;
  }

  private boolean isLoopHead(int line, int end) {
    List<Integer> from = sources.get(line);
    for(int i = from.size() - 1; i >= 0 && from.get(i) >= line; i--) {
      if(from.get(i) < end) return true;
    }
    return false;
  }

  /**
   * Parses [begin, end). Running off its end arrives at canon[end];
   * {@code loop} is the innermost loop around it.
   */
  private Sequence parse(int begin, int end, Loop loop) {
    long range = ((long) begin << 32) | end;
    Map<Loop, Sequence> known = memo.get(range);
    if(known == null) {
      known = new HashMap<Loop, Sequence>(2);
      memo.put(range, known);
    }
    Sequence sequence = known.get(loop);
    if(sequence == null) {
      sequence = parseNew(begin, end, loop);
      known.put(loop, sequence);
    }
    return sequence;
  }

  private Sequence parseNew(int begin, int end, Loop loop) {
    List<Shape> done = new ArrayList<Shape>();
    int cost = 0;
    int line = begin;
    boolean joined = true;
    while(line < end) {
      List<Shape> shapes = shapesAt(line, end, loop, joined);
      if(shapes == null) {
        line++;
        joined = false;
        continue;
      }
      shapes = bestPerResume(shapes);
      if(shapes.isEmpty()) return FAILURE;
      Shape shape = shapes.get(0);
      if(shapes.size() == 1) {
        done.add(shape);
        cost += shape.cost;
        line = shape.resume;
        joined = shape.joins;
        continue;
      }
      Sequence bestRest = null;
      Shape best = null;
      for(Shape candidate : shapes) {
        Sequence rest = parse(candidate.resume, end, loop);
        if(rest == FAILURE) continue;
        if(best == null || candidate.cost + rest.cost < best.cost + bestRest.cost) {
          best = candidate;
          bestRest = rest;
          if(best.cost + bestRest.cost == 0) break;
        }
      }
      if(best == null) return FAILURE;
      done.add(best);
      return new Sequence(done, cost + best.cost + bestRest.cost, bestRest);
    }
    return line == end ? new Sequence(done, cost, null) : FAILURE;
  }

  private static List<Shape> bestPerResume(List<Shape> shapes) {
    if(shapes.size() < 2) return shapes;
    List<Shape> best = new ArrayList<Shape>(shapes.size());
    for(Shape shape : shapes) {
      boolean found = false;
      for(int i = 0; i < best.size() && !found; i++) {
        if(best.get(i).resume == shape.resume) {
          found = true;
          if(shape.cost < best.get(i).cost) best.set(i, shape);
        }
      }
      if(!found) best.add(shape);
    }
    return best;
  }

  /** The possible statements at {@code line}, or null if it is a plain line. */
  private List<Shape> shapesAt(int line, int end, Loop outer, boolean joined) {
    if(!isLoopHead(line, end)) {
      return simpleShapesAt(line, end, outer, joined);
    }
    List<Shape> shapes = new ArrayList<Shape>();
    List<Integer> from = sources.get(line);
    // In tail position within a loop with this same head, the jumps back may
    // just as well belong to that loop.
    boolean inLoop = canon[end] == canon[line];
    if(inLoop) {
      List<Shape> simple = simpleShapesAt(line, end, outer, joined);
      if(simple == null) {
        shapes.add(new Shape(0, line + 1, false, null));
      } else {
        shapes.addAll(simple);
      }
    }
    for(int i = from.size() - 1; i >= 0 && from.get(i) >= line; i--) {
      int last = from.get(i);
      if(last >= end) continue;
      Shape loop = jump[last] ? closingRepeatLoop(line, last, outer) : repeatLoop(line, last, outer);
      if(loop == null && jump[last]) loop = whileLoop(line, last, outer);
      if(loop != null && loop.resume <= end) shapes.add(loop);
      if(!inLoop) break; // the loop has to include every jump to its head
    }
    if(shapes.isEmpty() && lenient) {
      List<Shape> simple = simpleShapesAt(line, end, outer, joined);
      if(simple != null) return simple;
      shapes.add(new Shape(0, line + 1, false, null));
    }
    return shapes;
  }

  private List<Shape> simpleShapesAt(int line, int end, Loop outer, boolean joined) {
    if(forEnd[line] != 0) {
      List<Shape> shapes = new ArrayList<Shape>(1);
      int after = forAfter[line];
      if(after <= end) {
        Loop loop = loop(after, forEnd[line], outer);
        Sequence body = parse(line + 1, forEnd[line], loop);
        if(body != FAILURE) {
          shapes.add(new Shape(body.cost, after, true, blocks -> emitBody(body, forEnd[line], loop, blocks)));
        }
      }
      return shapes;
    }
    if(jump[line]) return jumpShapes(line, end, outer, joined);
    if(nodeAt(line) != null) return ifShapes(nodeFrom[line], end, outer);
    return null;
  }

  // ==== Loops ====

  /** The loop from {@code head} to the unconditional jump back at {@code last}. */
  private Shape whileLoop(int head, int last, Loop outer) {
    int exit = canon[last + 1];
    Loop loop = loop(exit, last, outer);
    // If breaks have to close upvalues (5.4), that is done where they arrive,
    // and the condition skips it.
    int falseExit = collapsesBreaks && code.op(last + 1) == Op.CLOSE ? canon[last + 2] : exit;
    Shape conditional = null;
    int first = nodeFrom[head];
    if(first < nodes.length && nodes[first].line < last && isExpression(head, nodes[first].line)) {
      for(int i = lastContinued(first, last); i >= first && conditional == null; i--) {
        Branch condition = join(first, i, true);
        if(condition == null) continue;
        if(canon[condition.end] != exit && canon[condition.end] != falseExit) continue;
        int begin = condition.begin;
        Sequence body = parse(begin, last, loop);
        if(body == FAILURE) continue;
        conditional = new Shape(body.cost, last + 1, true, blocks -> {
          blocks.add(new WhileBlock(function, place(condition, begin, last + 1), r));
          emitBody(body, last, loop, blocks);
        });
      }
    }
    if(conditional != null && conditional.cost == 0) return conditional;
    Sequence body = parse(head, last, loop);
    if(body == FAILURE || conditional != null && conditional.cost <= body.cost) return conditional;
    return new Shape(body.cost, last + 1, true, blocks -> {
      blocks.add(new AlwaysLoop(function, head, last + 1));
      emitBody(body, last, loop, blocks);
    });
  }

  /** The loop from {@code head} to the condition whose jump back is at {@code last}. */
  private Shape repeatLoop(int head, int last, Loop outer) {
    return repeatLoop(head, last - 1, head, last + 1, outer);
  }

  /**
   * A Lua 5.4 repeat loop that has to close upvalues both on the way out and
   * on the way back ends like this:
   * <pre>
   *   condition; JMP -> L      -- if false
   *   CLOSE; JMP -> exit
   *   L: CLOSE; JMP -> head
   * </pre>
   * {@code last} is the jump to the head. (So do 5.0 and 5.1, but with the
   * body's locals in scope up to L, that is, as if it were
   * {@code while true do ... if condition then break end end}.)
   */
  private Shape closingRepeatLoop(int head, int last, Loop outer) {
    int back = last - 1;
    if(!closesRepeats || back - 4 < head || code.op(back) != Op.CLOSE || code.op(back - 2) != Op.CLOSE
        || !jump[back - 1] || canon[back - 1] != canon[last + 1] || nodeAt(back - 4) == null) return null;
    return repeatLoop(head, back - 4, back, last + 1, outer);
  }

  /** The repeat loop whose condition ends with {@code test} and leads to {@code back} if false. */
  private Shape repeatLoop(int head, int test, int back, int after, Loop outer) {
    int lastTest = nodeFrom[test];
    for(int first = firstContinued(lastTest, head); first <= lastTest; first++) {
      Branch condition = join(first, lastTest, true);
      if(condition == null || canon[condition.end] != canon[back]) continue;
      int end = nodes[first].line;
      Loop loop = loop(after, end, outer);
      Sequence body = parse(head, end, loop);
      if(body == FAILURE) continue;
      return new Shape(body.cost, after, true, blocks -> {
        blocks.add(new RepeatBlock(function, place(condition, test + 2, head), r));
        emitBody(body, end, loop, blocks);
      });
    }
    return null;
  }

  /** A Lua 5.0 while loop, entered by a jump to the condition at its end. */
  private Shape conditionLastLoop(int line, int last) {
    int head = line + 1;
    int start = target(line);
    Loop loop = loop(last + 1, last, null);
    if(jump[last]) {
      if(last != start) return null;
      Sequence body = parse(head, last, loop);
      if(body == FAILURE) return null;
      return new Shape(body.cost, last + 1, true, blocks -> {
        blocks.add(new AlwaysLoop(function, head, last + 1));
        body.emit(blocks);
      });
    }
    int lastTest = nodeFrom[last - 1];
    for(int first = firstContinued(lastTest, start); first <= lastTest; first++) {
      if(!isExpression(start, nodes[first].line)) continue;
      Branch condition = join(first, lastTest, true);
      if(condition == null || canon[condition.end] != canon[head]) continue;
      Sequence body = parse(head, start, loop);
      if(body == FAILURE) return null;
      return new Shape(body.cost, last + 1, true, blocks -> {
        blocks.add(new WhileBlock(function, place(condition.invert(), head, last + 1), r));
        body.emit(blocks);
      });
    }
    return null;
  }

  private int lastContinued(int first, int end) {
    int last = first;
    while(isContinued(last, end)) last++;
    return last;
  }

  private int firstContinued(int last, int begin) {
    int first = last;
    while(first > 0 && nodes[first - 1].line >= begin && isContinued(first - 1, length + 1)) first--;
    return first;
  }

  /** Sets the lines that the block made for a condition will cover. */
  private static Branch place(Branch condition, int begin, int end) {
    condition.begin = begin;
    condition.end = end;
    return condition;
  }

  // ==== Ifs ====

  private List<Shape> ifShapes(int first, int end, Loop loop) {
    // luac makes no jumps for constants, so a test without influence is more
    // likely an empty if than part of a condition.
    List<Shape> shapes = ifShapes(first, end, loop, false);
    if(shapes.isEmpty()) shapes = ifShapes(first, end, loop, true);
    if(shapes.isEmpty() && lenient) {
      Branch condition = nodes[first];
      if(condition.begin <= end) {
        addIf(shapes, condition, end, loop, IGNORED_JUMP);
        shapes.add(new Shape(2 * IGNORED_JUMP, condition.begin, false, null));
      }
    }
    return shapes;
  }

  private List<Shape> ifShapes(int first, int end, Loop loop, boolean allowIdleTests) {
    List<Shape> shapes = new ArrayList<Shape>();
    for(int last = lastContinued(first, end); last >= first && shapes.isEmpty(); last--) {
      Branch condition = join(first, last, allowIdleTests);
      if(condition == null || condition.begin > end) continue;
      boolean leaves = condition.end < condition.begin || condition.end > end;
      boolean breaks = leaves && canon[condition.end] == loop.breakTarget;
      // Only a repeat loop's condition can end a scope.
      int cost = scopeEnd[condition.begin - 1] ? 1 : 0;
      if(breaks && collapsesBreaks) shapes.add(conditionalBreak(condition, cost));
      for(int thenEnd : ends(condition.end, condition.begin, end)) {
        addIf(shapes, condition, thenEnd, loop, cost);
        addIfElse(shapes, condition, thenEnd, end, loop, cost);
      }
      if(breaks && !collapsesBreaks) shapes.add(conditionalBreak(condition, cost + 1));
      Loop continued = continuedLoop(canon[condition.end], loop);
      if(continued != null) {
        int begin = condition.begin;
        shapes.add(new Shape(cost + GOTO, begin, true, blocks -> {
          blocks.add(new IfThenEndBlock(function, place(condition.invert(), begin, begin), r));
          blocks.add(makeGoto(begin - 1, continued));
        }));
      }
    }
    return shapes;
  }

  /** {@code if not condition then break end}, without a jump for the break. */
  private Shape conditionalBreak(Branch condition, int cost) {
    int begin = condition.begin;
    return new Shape(cost, begin, true, blocks -> {
      blocks.add(new IfThenEndBlock(function, place(condition.invert(), begin, begin), r));
      blocks.add(new Break(function, begin - 1));
    });
  }

  private void addIf(List<Shape> shapes, Branch condition, int thenEnd, Loop loop, int cost) {
    int begin = condition.begin;
    Sequence body = parse(begin, thenEnd, loop);
    if(body == FAILURE) return;
    shapes.add(new Shape(cost + body.cost, thenEnd, true, blocks -> {
      blocks.add(new IfThenEndBlock(function, place(condition, begin, thenEnd), r));
      body.emit(blocks);
    }));
  }

  private void addIfElse(List<Shape> shapes, Branch condition, int elseBegin, int end, Loop loop, int baseCost) {
    int begin = condition.begin;
    int over = elseBegin - 1;
    if(over < begin || !jump[over] || isCloseOnly(over)) return;
    for(int elseEnd : ends(target(over), elseBegin, end)) {
      Sequence thenBody = parse(begin, over, loop);
      if(thenBody == FAILURE) return;
      Sequence elseBody = parse(elseBegin, elseEnd, loop);
      if(elseBody == FAILURE) continue;
      boolean emptyElse = elseBegin == elseEnd;
      int cost = baseCost + thenBody.cost + elseBody.cost;
      if(emptyElse && target(over) != elseEnd) cost++; // possible, but unlikely
      shapes.add(new Shape(cost, elseEnd, true, blocks -> {
        blocks.add(new IfThenElseBlock(function, place(condition, begin, elseBegin), emptyElse, r));
        thenBody.emit(blocks);
        if(!emptyElse) {
          blocks.add(new ElseEndBlock(function, elseBegin, elseEnd));
          elseBody.emit(blocks);
        }
      }));
    }
  }

  /**
   * The lines in [begin, end] that a jump to {@code target} may have been
   * meant for: the target itself, or else those from which control moves on
   * to it.
   */
  private List<Integer> ends(int target, int begin, int end) {
    List<Integer> lines = new ArrayList<Integer>();
    if(target >= begin && target <= end) {
      lines.add(target);
      return lines;
    }
    if(canon[end] == canon[target]) lines.add(end);
    for(int line : jumpsArriving.get(canon[target])) {
      if(line >= begin && line < end) lines.add(line);
    }
    return lines;
  }

  // ==== Jumps ====

  private List<Shape> jumpShapes(int line, int end, Loop loop, boolean joined) {
    List<Shape> shapes = new ArrayList<Shape>();
    int to = canon[line];
    boolean toNext = to == canon[line + 1];
    if(isCloseOnly(line)) {
      shapes.add(new Shape(0, line + 1, joined, null));
      return shapes;
    }
    if(conditionLast) {
      for(int last : sources.get(line + 1)) {
        if(target(line) <= last && target(line) > line && last < end) {
          Shape shape = conditionLastLoop(line, last);
          if(shape != null) shapes.add(shape);
        }
      }
    }
    boolean dead = !joined && isDead(line);
    if(to == loop.breakTarget) {
      shapes.add(new Shape(dead ? 2 : 0, line + 1, false, blocks -> blocks.add(new Break(function, line))));
    }
    Loop continued = continuedLoop(to, loop);
    if(continued != null) {
      shapes.add(new Shape(GOTO, line + 1, false, blocks -> blocks.add(makeGoto(line, continued))));
    }
    if(dead || toNext) {
      shapes.add(new Shape(1, line + 1, toNext && !dead, null));
    }
    for(int next : ends(target(line), line + 1, end)) {
      if(next > line + 1 && isUnused(line + 1, next)) {
        // What is left of `if true then ... else UNUSED end`.
        Sequence body = parse(line + 1, next, loop);
        if(body == FAILURE) continue;
        shapes.add(new Shape(next - line + body.cost, next, true, blocks -> {
          blocks.add(new IfThenEndBlock(function, new TrueNode(-1, false, line, line + 1, next), r));
          body.emit(blocks);
        }));
      }
    }
    if(lenient && shapes.isEmpty()) {
      shapes.add(new Shape(IGNORED_JUMP, line + 1, false, null));
    }
    return shapes;
  }

  /**
   * Whether a jump does nothing but close upvalues, as it leads to where
   * control would go anyway (5.2/5.3).
   */
  private boolean isCloseOnly(int line) {
    return closeJump && code.A(line) != 0 && canon[line] == canon[line + 1];
  }

  /** Whether the jump can never execute, given that no statement ends at it. */
  private boolean isDead(int line) {
    if(line < 2 || !sources.get(line).isEmpty()) return false;
    switch(code.op(line - 1)) {
      case RETURN:
      case RETURN0:
      case RETURN1:
        return true;
      default:
        return jump[line - 1];
    }
  }

  /** Whether nothing outside of [begin, end) jumps into it. */
  private boolean isUnused(int begin, int end) {
    for(int line = begin; line < end; line++) {
      for(int source : sources.get(line)) {
        if(source < begin || source >= end) return false;
      }
    }
    return true;
  }

}
