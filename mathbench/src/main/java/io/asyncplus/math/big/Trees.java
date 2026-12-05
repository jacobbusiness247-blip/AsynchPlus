package io.asyncplus.math.big;

import io.asyncplus.math.big.BigMath.Pqt;
import java.math.BigInteger;
import java.util.concurrent.RecursiveTask;
import java.util.function.BinaryOperator;

/**
 * The product tree (n!) and Chudnovsky binary splitting with a pluggable multiply, sequential
 * or as fork/join trees. These are the plain Java and expert Java styles; the AsyncPlus style is
 * the generated {@code BigMathPar}.
 */
public final class Trees {
    private Trees() {
    }

    // ------------------------------------------------------------------ sequential trees

    public static BigInteger product(int lo, int hi, BinaryOperator<BigInteger> mul) {
        if (hi - lo <= BigMath.PRODUCT_LEAF) {
            return BigMath.productLeaf(lo, hi);
        }
        int mid = (lo + hi) >>> 1;
        return mul.apply(product(lo, mid, mul), product(mid, hi, mul));
    }

    public static Pqt split(long a, long b, BinaryOperator<BigInteger> mul) {
        if (b - a == 1) {
            return BigMath.term(a);
        }
        long m = (a + b) / 2;
        Pqt l = split(a, m, mul);
        Pqt r = split(m, b, mul);
        return combine(l, r, mul);
    }

    static Pqt combine(Pqt l, Pqt r, BinaryOperator<BigInteger> mul) {
        return new Pqt(mul.apply(l.p(), r.p()), mul.apply(l.q(), r.q()),
                mul.apply(l.t(), r.q()).add(mul.apply(l.p(), r.t())));
    }

    // ------------------------------------------------------------------ fork/join trees

    /**
     * Expert product tree: fork/join down to ranges of {@code cutoff} numbers, sequential below.
     * The multiply passed in may itself be parallel (parallelMultiply, ToomForkJoin): it then
     * forks into the same pool, two levels that do not know about each other.
     */
    public static final class ProductTask extends RecursiveTask<BigInteger> {
        final int lo;
        final int hi;
        final int cutoff;
        final BinaryOperator<BigInteger> mul;

        public ProductTask(int lo, int hi, int cutoff, BinaryOperator<BigInteger> mul) {
            this.lo = lo;
            this.hi = hi;
            this.cutoff = cutoff;
            this.mul = mul;
        }

        @Override
        protected BigInteger compute() {
            if (hi - lo <= cutoff) {
                return product(lo, hi, mul);
            }
            int mid = (lo + hi) >>> 1;
            ProductTask left = new ProductTask(lo, mid, cutoff, mul);
            left.fork();
            BigInteger right = new ProductTask(mid, hi, cutoff, mul).compute();
            return mul.apply(left.join(), right);
        }
    }

    /**
     * Expert binary splitting: the two halves fork/join down to {@code cutoff} terms, and at each
     * forked node three of the four products are forked too.
     */
    public static final class SplitTask extends RecursiveTask<Pqt> {
        final long a;
        final long b;
        final long cutoff;
        final BinaryOperator<BigInteger> mul;

        public SplitTask(long a, long b, long cutoff, BinaryOperator<BigInteger> mul) {
            this.a = a;
            this.b = b;
            this.cutoff = cutoff;
            this.mul = mul;
        }

        @Override
        protected Pqt compute() {
            if (b - a <= cutoff) {
                return split(a, b, mul);
            }
            long m = (a + b) / 2;
            SplitTask left = new SplitTask(a, m, cutoff, mul);
            left.fork();
            Pqt r = new SplitTask(m, b, cutoff, mul).compute();
            Pqt l = left.join();
            Mul p = new Mul(l.p(), r.p(), mul);
            Mul q = new Mul(l.q(), r.q(), mul);
            Mul t1 = new Mul(l.t(), r.q(), mul);
            p.fork();
            q.fork();
            t1.fork();
            BigInteger t2 = mul.apply(l.p(), r.t());
            return new Pqt(p.join(), q.join(), t1.join().add(t2));
        }
    }

    static final class Mul extends RecursiveTask<BigInteger> {
        final BigInteger x;
        final BigInteger y;
        final BinaryOperator<BigInteger> mul;

        Mul(BigInteger x, BigInteger y, BinaryOperator<BigInteger> mul) {
            this.x = x;
            this.y = y;
            this.mul = mul;
        }

        @Override
        protected BigInteger compute() {
            return mul.apply(x, y);
        }
    }
}
