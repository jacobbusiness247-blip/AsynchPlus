package io.asyncplus.projects.p4divide;

/** Plain Java without concurrency. */
public final class SequentialTreeEvaluator implements TreeEvaluator {
    @Override
    public long eval(ExprTree t) {
        return TreeEvaluator.evalSequential(t);
    }
}
