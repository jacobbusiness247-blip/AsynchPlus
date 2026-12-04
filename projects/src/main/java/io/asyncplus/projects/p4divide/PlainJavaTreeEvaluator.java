package io.asyncplus.projects.p4divide;

import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveTask;

/** Plain Java concurrent version with fork/join. */
public final class PlainJavaTreeEvaluator implements TreeEvaluator {
    @Override
    public long eval(ExprTree t) {
        return ForkJoinPool.commonPool().invoke(new EvalTask(t));
    }

    private static final class EvalTask extends RecursiveTask<Long> {
        private final ExprTree t;

        EvalTask(ExprTree t) {
            this.t = t;
        }

        @Override
        protected Long compute() {
            if (t.size() <= THRESHOLD) {
                return TreeEvaluator.evalSequential(t);
            }
            ExprTree left;
            ExprTree right;
            boolean add;
            if (t instanceof ExprTree.Add a) {
                left = a.left();
                right = a.right();
                add = true;
            } else {
                ExprTree.Mul m = (ExprTree.Mul) t;
                left = m.left();
                right = m.right();
                add = false;
            }
            EvalTask l = new EvalTask(left);
            l.fork();
            long r = new EvalTask(right).compute();
            long lv = l.join();
            return add ? (lv + r) % ExprTree.MOD : Math.floorMod(lv * r, ExprTree.MOD);
        }
    }
}
