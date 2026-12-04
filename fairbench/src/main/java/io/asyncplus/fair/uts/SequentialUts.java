package io.asyncplus.fair.uts;

/** Sequential depth-first count. */
public final class SequentialUts implements Uts {
    @Override
    public long count(Params p) {
        long total = 1;
        for (int i = 0; i < p.rootChildren(); i++) {
            total += Uts.countSubtree(Uts.child(p.seed(), i, p.work()), p);
        }
        return total;
    }
}
