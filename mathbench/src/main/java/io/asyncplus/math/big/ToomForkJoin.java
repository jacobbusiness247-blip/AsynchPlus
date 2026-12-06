package io.asyncplus.math.big;

import java.math.BigInteger;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.ForkJoinTask;
import java.util.concurrent.RecursiveTask;

/**
 * {@link BigMath#mul} with the scheduling of the JDK's {@code BigInteger.parallelMultiply}: the
 * five products are fork/join tasks down to a recursion depth of
 * {@code 32 - numberOfLeadingZeros(parallelism)} (log2 of the pool size, rounded up), then
 * sequential. Same arithmetic as {@link BigMath}, so the comparison is about scheduling only.
 */
public final class ToomForkJoin {
    private ToomForkJoin() {
    }

    /** The JDK's depth limit for a pool of this size. */
    public static int jdkDepth(int parallelism) {
        return 32 - Integer.numberOfLeadingZeros(parallelism);
    }

    /** Multiplies on the current fork/join pool (or the common pool when called from outside one). */
    public static BigInteger mul(BigInteger a, BigInteger b) {
        ForkJoinPool pool = ForkJoinTask.inForkJoinPool() ? ForkJoinTask.getPool() : ForkJoinPool.commonPool();
        return mul(a, b, 0, jdkDepth(pool.getParallelism()));
    }

    static BigInteger mul(BigInteger a, BigInteger b, int depth, int maxDepth) {
        if (depth >= maxDepth) {
            return BigMath.mul(a, b);
        }
        if (!ForkJoinTask.inForkJoinPool()) {
            return ForkJoinPool.commonPool().invoke(new Op(a, b, depth, maxDepth));
        }
        int bits = Math.max(a.bitLength(), b.bitLength());
        if (bits < BigMath.LEAF_BITS || Math.min(a.bitLength(), b.bitLength()) < bits / 4) {
            return a.multiply(b);
        }
        if (a.signum() < 0 || b.signum() < 0) {
            BigInteger m = mul(a.abs(), b.abs(), depth, maxDepth);
            return a.signum() * b.signum() < 0 ? m.negate() : m;
        }
        int k = (bits + 2) / 3;
        BigInteger a0 = BigMath.slice(a, 0, k);
        BigInteger a1 = BigMath.slice(a, k, k);
        BigInteger a2 = a.shiftRight(2 * k);
        BigInteger b0 = BigMath.slice(b, 0, k);
        BigInteger b1 = BigMath.slice(b, k, k);
        BigInteger b2 = b.shiftRight(2 * k);
        BigInteger da1 = a2.add(a0);
        BigInteger db1 = b2.add(b0);
        BigInteger am1 = da1.subtract(a1);
        BigInteger bm1 = db1.subtract(b1);
        BigInteger ap1 = da1.add(a1);
        BigInteger bp1 = db1.add(b1);
        BigInteger ap2 = ap1.add(a2).shiftLeft(1).subtract(a0);
        BigInteger bp2 = bp1.add(b2).shiftLeft(1).subtract(b0);

        int d = depth + 1;
        Op v0 = new Op(a0, b0, d, maxDepth);
        Op v1 = new Op(ap1, bp1, d, maxDepth);
        Op vm1 = new Op(am1, bm1, d, maxDepth);
        Op v2 = new Op(ap2, bp2, d, maxDepth);
        v0.fork();
        v1.fork();
        vm1.fork();
        v2.fork();
        BigInteger vinf = mul(a2, b2, d, maxDepth);
        return BigMath.interpolate(v0.join(), v1.join(), vm1.join(), v2.join(), vinf, k);
    }

    static final class Op extends RecursiveTask<BigInteger> {
        final BigInteger a;
        final BigInteger b;
        final int depth;
        final int maxDepth;

        Op(BigInteger a, BigInteger b, int depth, int maxDepth) {
            this.a = a;
            this.b = b;
            this.depth = depth;
            this.maxDepth = maxDepth;
        }

        @Override
        protected BigInteger compute() {
            return mul(a, b, depth, maxDepth);
        }
    }
}
