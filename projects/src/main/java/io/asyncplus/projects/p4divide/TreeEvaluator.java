package io.asyncplus.projects.p4divide;

/** Requirement: evaluate the tree. Subtrees with at most THRESHOLD leaves are evaluated sequentially. */
public interface TreeEvaluator {
    long eval(ExprTree t);

    int THRESHOLD = 16;

    static long evalSequential(ExprTree t) {
        return switch (t) {
            case ExprTree.Leaf l -> l.value();
            case ExprTree.Add a -> (evalSequential(a.left()) + evalSequential(a.right())) % ExprTree.MOD;
            case ExprTree.Mul m -> Math.floorMod(evalSequential(m.left()) * evalSequential(m.right()), ExprTree.MOD);
        };
    }
}
