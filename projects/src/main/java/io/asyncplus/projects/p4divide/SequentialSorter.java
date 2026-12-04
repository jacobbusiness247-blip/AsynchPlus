package io.asyncplus.projects.p4divide;

import java.util.Arrays;

/** Plain Java without concurrency: top-down merge sort. */
public final class SequentialSorter implements Sorter {
    @Override
    public void sort(int[] a) {
        sort(a, new int[a.length], 0, a.length);
    }

    private static void sort(int[] a, int[] tmp, int lo, int hi) {
        if (hi - lo <= THRESHOLD) {
            Arrays.sort(a, lo, hi);
            return;
        }
        int mid = (lo + hi) >>> 1;
        sort(a, tmp, lo, mid);
        sort(a, tmp, mid, hi);
        Sorter.merge(a, tmp, lo, mid, hi);
    }
}
