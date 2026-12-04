package io.asyncplus.projects.p4divide;

import java.util.Arrays;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.RecursiveAction;

/** Plain Java concurrent version: the standard fork/join merge sort. */
public final class PlainJavaSorter implements Sorter {
    @Override
    public void sort(int[] a) {
        ForkJoinPool.commonPool().invoke(new SortTask(a, new int[a.length], 0, a.length));
    }

    private static final class SortTask extends RecursiveAction {
        private final int[] a;
        private final int[] tmp;
        private final int lo;
        private final int hi;

        SortTask(int[] a, int[] tmp, int lo, int hi) {
            this.a = a;
            this.tmp = tmp;
            this.lo = lo;
            this.hi = hi;
        }

        @Override
        protected void compute() {
            if (hi - lo <= THRESHOLD) {
                Arrays.sort(a, lo, hi);
                return;
            }
            int mid = (lo + hi) >>> 1;
            invokeAll(new SortTask(a, tmp, lo, mid), new SortTask(a, tmp, mid, hi));
            Sorter.merge(a, tmp, lo, mid, hi);
        }
    }
}
