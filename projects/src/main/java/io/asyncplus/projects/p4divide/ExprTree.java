package io.asyncplus.projects.p4divide;

import java.util.SplittableRandom;

/**
 * An arithmetic expression tree whose leaves are expensive to evaluate (each leaf runs
 * a CPU-bound hash loop). Values are computed modulo a prime to stay in {@code long}.
 */
public sealed interface ExprTree {
    long MOD = 1_000_000_007L;

    int size();

    record Leaf(long seed, int work) implements ExprTree {
        public long value() {
            long h = seed;
            for (int i = 0; i < work; i++) {
                h ^= h << 13;
                h ^= h >>> 7;
                h ^= h << 17;
            }
            return Math.floorMod(h, MOD);
        }

        @Override
        public int size() {
            return 1;
        }
    }

    record Add(ExprTree left, ExprTree right, int size) implements ExprTree {
    }

    record Mul(ExprTree left, ExprTree right, int size) implements ExprTree {
    }

    /** A random balanced-ish tree with {@code leaves} leaves. */
    static ExprTree random(int leaves, int work, long seed) {
        return build(leaves, work, new SplittableRandom(seed));
    }

    private static ExprTree build(int leaves, int work, SplittableRandom r) {
        if (leaves == 1) {
            return new Leaf(r.nextLong(), work);
        }
        int left = Math.max(1, (int) (leaves * (0.3 + 0.4 * r.nextDouble())));
        left = Math.min(left, leaves - 1);
        ExprTree l = build(left, work, r);
        ExprTree rt = build(leaves - left, work, r);
        return r.nextBoolean() ? new Add(l, rt, leaves) : new Mul(l, rt, leaves);
    }
}
