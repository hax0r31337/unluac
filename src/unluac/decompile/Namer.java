package unluac.decompile;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import unluac.decompile.block.Block;
import unluac.decompile.statement.Assignment;
import unluac.decompile.statement.IfStatement;
import unluac.decompile.statement.Statement;
import unluac.decompile.target.Target;
import unluac.decompile.target.VariableTarget;

/**
 * Names the variables of a stripped function. Locals are numbered in the
 * order they are printed, which after {@link Restructurer} is not the order
 * of the bytecode. Numbering restarts in every function, so a name can recur
 * in a nested one; a name the function already uses for an upvalue is skipped,
 * since a local of that name would capture the upvalue's references.
 */
class Namer {

  private final Set<String> upvalues;
  private final Set<Declaration> named = new HashSet<Declaration>();
  private int seq = 0;

  Namer(Set<String> upvalues) {
    this.upvalues = upvalues;
  }

  void name(Declaration decl, String prefix) {
    if(!named.add(decl)) return;
    do {
      decl.name = prefix + decl.register + "_" + seq++;
    } while(upvalues.contains(decl.name));
  }

  void nameLocals(List<Statement> stmts) {
    for(Statement stmt : stmts) {
      if(stmt instanceof Assignment && ((Assignment) stmt).isDeclare()) {
        for(Target target : ((Assignment) stmt).getTargets()) {
          if(target instanceof VariableTarget) {
            name(((VariableTarget) target).decl, "L");
          }
        }
      } else if(stmt instanceof IfStatement) {
        IfStatement s = (IfStatement) stmt;
        nameLocals(s.thenBody);
        if(s.elseBody != null) nameLocals(s.elseBody);
      } else if(stmt instanceof Block) {
        Block block = (Block) stmt;
        for(Declaration decl : block.getLoopVariables()) {
          nameLoopVariable(decl);
        }
        if(block.getStatements() != null) nameLocals(block.getStatements());
      }
    }
  }

  private void nameLoopVariable(Declaration decl) {
    if(!named.add(decl)) return;
    String base = "_FORV_" + decl.register + "_";
    decl.name = base;
    for(int i = 1; upvalues.contains(decl.name); i++) {
      decl.name = base + i + "_";
    }
  }

}
