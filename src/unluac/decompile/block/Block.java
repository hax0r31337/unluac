package unluac.decompile.block;

import java.util.Collections;
import java.util.List;

import unluac.decompile.Declaration;
import unluac.decompile.Decompiler;
import unluac.decompile.Registers;
import unluac.decompile.operation.Operation;
import unluac.decompile.statement.Statement;
import unluac.parse.LFunction;

abstract public class Block extends Statement implements Comparable<Block> {

  protected final LFunction function;
  public int begin;
  public int end;
  public boolean loopRedirectAdjustment = false;
  
  public Block(LFunction function, int begin, int end) {
    this.function = function;
    this.begin = begin;
    this.end = end;
  }
  
  abstract public void addStatement(Statement statement);

  /**
   * Materializes any expressions this block prints that are still held in
   * pre-expression form (branch conditions, loop bounds read out of
   * {@link Registers}). Called once per block after decompilation completes
   * and before the {@link unluac.decompile.Optimizer} runs, so that
   * conditions exist as rewritable {@link unluac.decompile.expression.Expression}
   * trees at optimize time and printing sees any folds made into them.
   */
  public void resolve() {
    // no-op by default
  }

  /**
   * The mutable list of statements this block contains, or {@code null} if it
   * is not a simple statement container. Exposed so the post-decompilation
   * {@link unluac.decompile.Optimizer} can rewrite block bodies in place.
   */
  public List<Statement> getStatements() {
    return null;
  }

  /** The variables this block declares in its header, if it is a for loop. */
  public List<Declaration> getLoopVariables() {
    return Collections.emptyList();
  }

  @Override
  public boolean isMultiline() {
    return isContainer();
  }

  public boolean contains(Block block) {
    return begin <= block.begin && end >= block.end;
  }
  
  public boolean contains(int line) {
    return begin <= line && line < end;
  }
  
  public int scopeEnd() {
    return end - 1;
  }
  
  /**
   * An unprotected block is one that ends in a JMP instruction.
   * If this is the case, any inner statement that tries to jump
   * to the end of this block will be redirected.
   * 
   * (One of the lua compiler's few optimizations is that is changes
   * any JMP that targets another JMP to the ultimate target. This
   * is what I call redirection.)
   */
  abstract public boolean isUnprotected();
  
  abstract public int getLoopback();
  
  abstract public boolean breakable();
  
  abstract public boolean isContainer();
  
  @Override
  public int compareTo(Block block) {
    if(this.begin < block.begin) {
      return -1;
    } else if(this.begin == block.begin) {
      if(this.end < block.end) {
        return 1;
      } else if(this.end == block.end) {
        if(this.isContainer() && !block.isContainer()) {
          return -1;
        } else if(!this.isContainer() && block.isContainer()) {
          return 1;
        } else {
          return 0;
        }
      } else {
        return -1;
      }
    } else {
      return 1;
    }
  }  
  
  public Operation process(Decompiler d) {
    final Statement statement = this;
    return new Operation(end - 1) {
      
      @Override
      public Statement process(Registers r, Block block) {
        return statement;
      }
      
    };
  }
  
}
