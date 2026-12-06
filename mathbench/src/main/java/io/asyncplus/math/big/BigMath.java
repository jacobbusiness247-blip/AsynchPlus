package io.asyncplus.math.big;

import io.asyncplus.Parallel;
import java.math.BigInteger;
import java.util.function.BinaryOperator;

/**
 * Huge-integer algorithms written as plain sequential code: Toom-Cook-3 multiplication, the
 * product tree behind n!, and Chudnovsky's binary splitting for the digits of pi.
 *
 * <p>Toom-Cook-3 multiplication of huge integers, written as plain sequential code over the
 * public {@link BigInteger} API. It follows the JDK's own {@code multiplyToomCook3} (Bodrato's
 * evaluation and interpolation): split each number in three, make five products of numbers a
 * third of the size, and recombine. Below {@link #LEAF_BITS} it calls {@link BigInteger#multiply},
 * which runs the JDK's sequential Karatsuba or Toom-Cook-3.
 *
 * <p>The five products are independent. The AsyncPlus compiler step ({@code @Parallel}) turns
 * them into a balanced tree of parallel opportunities at every level, in the generated
 * {@code BigMathPar}. {@link ToomForkJoin} is the same code with the JDK's depth-limited fork/join
 * scheme, so the two differ only in scheduling.</p>
 *
 * <p>The trees call {@link #mul}, so in the generated class one scheduler sees all three levels:
 * the tree, the independent products at each tree node, and the five products inside each
 * multiply.</p>
 */
public final class BigMath {
    private BigMath() {
    }

    /** Below this many bits per operand, use the JDK's sequential multiply. */
    static final int LEAF_BITS = Integer.getInteger("toom.leafBits", 1 << 17);

    @Parallel
    public static BigInteger mul(BigInteger a, BigInteger b) {
        int bits = Math.max(a.bitLength(), b.bitLength());
        if (bits < LEAF_BITS || Math.min(a.bitLength(), b.bitLength()) < bits / 4) {
            return a.multiply(b);
        }
        if (a.signum() < 0 || b.signum() < 0) {
            BigInteger m = mul(a.abs(), b.abs());
            return a.signum() * b.signum() < 0 ? m.negate() : m;
        }
        int k = (bits + 2) / 3;
        BigInteger a0 = slice(a, 0, k);
        BigInteger a1 = slice(a, k, k);
        BigInteger a2 = a.shiftRight(2 * k);
        BigInteger b0 = slice(b, 0, k);
        BigInteger b1 = slice(b, k, k);
        BigInteger b2 = b.shiftRight(2 * k);

        BigInteger da1 = a2.add(a0);
        BigInteger db1 = b2.add(b0);
        BigInteger am1 = da1.subtract(a1);
        BigInteger bm1 = db1.subtract(b1);
        BigInteger ap1 = da1.add(a1);
        BigInteger bp1 = db1.add(b1);
        BigInteger ap2 = ap1.add(a2).shiftLeft(1).subtract(a0);
        BigInteger bp2 = bp1.add(b2).shiftLeft(1).subtract(b0);

        BigInteger v0 = mul(a0, b0);
        BigInteger v1 = mul(ap1, bp1);
        BigInteger vm1 = mul(am1, bm1);
        BigInteger v2 = mul(ap2, bp2);
        BigInteger vinf = mul(a2, b2);

        return interpolate(v0, v1, vm1, v2, vinf, k);
    }

    /** Bits [from, from + len) of a non-negative number. */
    static BigInteger slice(BigInteger x, int from, int len) {
        BigInteger s = from == 0 ? x : x.shiftRight(from);
        if (s.bitLength() <= len) {
            return s;
        }
        return s.and(BigInteger.ONE.shiftLeft(len).subtract(BigInteger.ONE));
    }

    private static final BigInteger THREE = BigInteger.valueOf(3);

    /** Bodrato's interpolation sequence, as in the JDK. */
    static BigInteger interpolate(BigInteger v0, BigInteger v1, BigInteger vm1, BigInteger v2, BigInteger vinf,
            int k) {
        BigInteger t2 = v2.subtract(vm1).divide(THREE);
        BigInteger tm1 = v1.subtract(vm1).shiftRight(1);
        BigInteger t1 = v1.subtract(v0);
        t2 = t2.subtract(t1).shiftRight(1);
        t1 = t1.subtract(tm1).subtract(vinf);
        t2 = t2.subtract(vinf.shiftLeft(1));
        tm1 = tm1.subtract(t2);
        return vinf.shiftLeft(k).add(t2).shiftLeft(k).add(t1).shiftLeft(k).add(tm1).shiftLeft(k).add(v0);
    }
    // ------------------------------------------------------------------ n! by product tree

    /** Product of lo, lo + 1, ..., hi - 1, as a balanced tree of multiplies. */
    @Parallel
    public static BigInteger product(int lo, int hi) {
        if (hi - lo <= PRODUCT_LEAF) {
            return productLeaf(lo, hi);
        }
        int mid = (lo + hi) >>> 1;
        BigInteger left = product(lo, mid);
        BigInteger right = product(mid, hi);
        return mul(left, right);
    }

    static final int PRODUCT_LEAF = 32;

    static BigInteger productLeaf(int lo, int hi) {
        BigInteger r = BigInteger.ONE;
        long acc = 1;
        for (int i = lo; i < hi; i++) {
            if (Math.multiplyHigh(acc, i) != 0 || acc * i < 0) {
                r = r.multiply(BigInteger.valueOf(acc));
                acc = 1;
            }
            acc *= i;
        }
        return r.multiply(BigInteger.valueOf(acc));
    }

    // ------------------------------------------------------------------ pi (Chudnovsky)

    /** P, Q, T of a binary-splitting range: pi = 426880 sqrt(10005) Q / T over all terms. */
    public record Pqt(BigInteger p, BigInteger q, BigInteger t) {
    }

    static final BigInteger C3_OVER_24 = BigInteger.valueOf(640320).pow(3).divide(BigInteger.valueOf(24));

    /** Terms needed for this many decimal digits (each term adds about 14.18 digits). */
    public static long terms(int digits) {
        return (long) (digits / 14.181647462725477) + 2;
    }

    /** Binary splitting over terms [a, b). The four products at each node are independent. */
    @Parallel
    public static Pqt split(long a, long b) {
        if (b - a == 1) {
            return term(a);
        }
        long m = (a + b) / 2;
        Pqt l = split(a, m);
        Pqt r = split(m, b);
        BigInteger p = mul(l.p(), r.p());
        BigInteger q = mul(l.q(), r.q());
        BigInteger t1 = mul(l.t(), r.q());
        BigInteger t2 = mul(l.p(), r.t());
        return new Pqt(p, q, t1.add(t2));
    }

    static Pqt term(long a) {
        if (a == 0) {
            return new Pqt(BigInteger.ONE, BigInteger.ONE, BigInteger.valueOf(13591409));
        }
        BigInteger p = BigInteger.valueOf(6 * a - 5).multiply(BigInteger.valueOf(2 * a - 1))
                .multiply(BigInteger.valueOf(6 * a - 1));
        BigInteger q = BigInteger.valueOf(a).pow(3).multiply(C3_OVER_24);
        BigInteger t = p.multiply(BigInteger.valueOf(13591409 + 545140134L * a));
        return new Pqt(p, q, (a & 1) == 1 ? t.negate() : t);
    }

    /**
     * The final, mostly sequential step: floor(pi * 10^digits) from the root's Q and T, with the
     * given multiply for the one large product. The square root and the division run on one
     * thread in the JDK; the benchmark times this step separately.
     */
    public static BigInteger piDigits(Pqt root, int digits, BinaryOperator<BigInteger> multiply) {
        BigInteger scale = BigInteger.TEN.pow(digits);
        BigInteger sqrt = BigInteger.valueOf(10005).multiply(scale.multiply(scale)).sqrt();
        BigInteger num = multiply.apply(root.q().multiply(BigInteger.valueOf(426880)), sqrt);
        return num.divide(root.t());
    }
}
