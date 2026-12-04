package io.asyncplus.projects.p4divide;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import java.util.Arrays;

/** AsyncPlus version: the recursion is a tree of par expressions. */
public final class AsyncPlusSorter implements Sorter {
    @Override
    public void sort(int[] a) {
        sort(a, new int[a.length], 0, a.length).run();
    }

    private static Expr<Void> sort(int[] a, int[] tmp, int lo, int hi) {
        if (hi - lo <= THRESHOLD) {
            return compute(() -> {
                Arrays.sort(a, lo, hi);
                return null;
            });
        }
        int mid = (lo + hi) >>> 1;
        return defer(() -> par(sort(a, tmp, lo, mid), sort(a, tmp, mid, hi))
                .map(done -> {
                    Sorter.merge(a, tmp, lo, mid, hi);
                    return null;
                }));
    }
}
