package io.asyncplus.fair.uts;

import java.util.Arrays;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveTask;

/**
 * Reference approach: the UTS benchmark's work stealing with on-demand splitting. Each
 * worker runs depth-first on its own explicit stack and hands half of its stack to a new
 * task only when other workers are short of work. No fixed cutoff is needed.
 */
public final class ReferenceUts implements Uts {
    @Override
    public long count(Params p) {
        long[] roots = new long[p.rootChildren()];
        for (int i = 0; i < roots.length; i++) {
            roots[i] = Uts.child(p.seed(), i, p.work());
        }
        return 1 + ForkJoinPool.commonPool().invoke(new Worker(roots, roots.length, p));
    }

    private static final class Worker extends RecursiveTask<Long> {
        private long[] stack;
        private int top;
        private final Params p;

        Worker(long[] stack, int top, Params p) {
            this.stack = stack;
            this.top = top;
            this.p = p;
        }

        @Override
        protected Long compute() {
            long count = 0;
            java.util.List<Worker> forked = new java.util.ArrayList<>();
            int sinceCheck = 0;
            while (top > 0) {
                if (++sinceCheck >= 64 && top >= 2 && getSurplusQueuedTaskCount() < 2) {
                    sinceCheck = 0;
                    int half = top / 2;
                    long[] given = Arrays.copyOfRange(stack, 0, half);
                    System.arraycopy(stack, half, stack, 0, top - half);
                    top -= half;
                    Worker w = new Worker(given, half, p);
                    w.fork();
                    forked.add(w);
                }
                long s = stack[--top];
                count++;
                int n = Uts.numChildren(s, false, p);
                if (top + n > stack.length) {
                    stack = Arrays.copyOf(stack, Math.max(stack.length * 2, top + n));
                }
                for (int i = 0; i < n; i++) {
                    stack[top++] = Uts.child(s, i, p.work());
                }
            }
            for (Worker w : forked) {
                count += w.join();
            }
            return count;
        }
    }
}
