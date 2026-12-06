package io.asyncplus.math;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.asyncplus.Par;
import io.asyncplus.math.big.BigMath;
import io.asyncplus.math.big.BigMath.Pqt;
import io.asyncplus.math.big.BigMathPar;
import io.asyncplus.math.big.ToomForkJoin;
import io.asyncplus.math.big.Trees;
import io.asyncplus.math.sparse.Csr;
import io.asyncplus.math.sparse.SpGemm;
import java.math.BigInteger;
import java.util.Random;
import java.util.concurrent.ForkJoinPool;
import org.junit.jupiter.api.Test;

class MathTest {
    static final ForkJoinPool POOL = new ForkJoinPool(4);

    /** Dense reference product, for small matrices. */
    static double[][] dense(Csr a, Csr b) {
        double[][] c = new double[a.rows()][b.cols()];
        for (int i = 0; i < a.rows(); i++) {
            for (int p = a.rowPtr()[i]; p < a.rowPtr()[i + 1]; p++) {
                int k = a.col()[p];
                for (int q = b.rowPtr()[k]; q < b.rowPtr()[k + 1]; q++) {
                    c[i][b.col()[q]] += a.val()[p] * b.val()[q];
                }
            }
        }
        return c;
    }

    static void assertMatches(double[][] want, Csr got) {
        double[][] g = new double[got.rows()][got.cols()];
        for (int i = 0; i < got.rows(); i++) {
            for (int p = got.rowPtr()[i]; p < got.rowPtr()[i + 1]; p++) {
                g[i][got.col()[p]] += got.val()[p];
            }
        }
        for (int i = 0; i < want.length; i++) {
            for (int j = 0; j < want[i].length; j++) {
                assertEquals(want[i][j], g[i][j], 1e-9, "C[" + i + "][" + j + "]");
            }
        }
    }

    @Test
    void everySparseStyleGivesTheSameProduct() {
        for (Csr a : new Csr[] {Csr.rmat(8, 8, 0.57, 1), Csr.rmat(8, 8, 0.57, 2, false), Csr.rmat(7, 4, 0.25, 3),
                Csr.grid(12, 2), Csr.grid(5, 3)}) {
            Csr b = a.transpose();
            double[][] want = dense(a, b);
            Csr seq = SpGemm.sequential(a, b);
            assertMatches(want, seq);
            assertTrue(seq.sameAs(SpGemm.asyncPlus(a, b), 1e-12));
            assertTrue(seq.sameAs(SpGemm.parallelStream(a, b), 1e-12));
            assertTrue(seq.sameAs(SpGemm.balanced(a, b, POOL, 4), 1e-12));
            assertTrue(seq.sameAs(SpGemm.ejml(SpGemm.toEjmlTransposed(a), SpGemm.toEjmlTransposed(b)), 1e-9));
            assertTrue(seq.sameAs(SpGemm.ejmlMt(SpGemm.toEjmlTransposed(a), SpGemm.toEjmlTransposed(b)), 1e-9));
        }
    }

    @Test
    void rectangularAndEmptyRows() {
        int[] r = {0, 0, 2, 2, 4};
        int[] c = {1, 5, 0, 5, 3};
        double[] v = {1, 2, 3, 4, 5};
        Csr a = Csr.fromCoo(6, 7, r, c, v, r.length); // rows 1, 3 and 5 empty
        Csr b = a.transpose();
        assertMatches(dense(a, b), SpGemm.asyncPlus(a, b));
        assertMatches(dense(b, a), SpGemm.asyncPlus(b, a));
    }

    @Test
    void toomMatchesTheJdk() {
        Random rnd = new Random(7);
        int[] sizes = {10, 1000, 200_000, 400_001, 1_000_000};
        for (int bitsA : sizes) {
            for (int bitsB : new int[] {bitsA, bitsA / 3 + 1}) {
                for (int sign = 0; sign < 4; sign++) {
                    BigInteger x = new BigInteger(bitsA, rnd);
                    BigInteger y = new BigInteger(bitsB, rnd);
                    x = (sign & 1) == 1 ? x.negate() : x;
                    y = (sign & 2) == 2 ? y.negate() : y;
                    BigInteger want = x.multiply(y);
                    BigInteger fx = x;
                    BigInteger fy = y;
                    assertEquals(want, BigMath.mul(x, y));
                    assertEquals(want, Par.run(() -> BigMathPar.mul(fx, fy)));
                    assertEquals(want, POOL.submit(() -> ToomForkJoin.mul(fx, fy)).join());
                }
            }
        }
    }

    @Test
    void factorialStylesAgree() {
        int n = 30_000;
        BigInteger want = BigInteger.ONE;
        for (int i = 2; i <= n; i++) {
            want = want.multiply(BigInteger.valueOf(i));
        }
        assertEquals(want, Trees.product(1, n + 1, BigInteger::multiply));
        assertEquals(want, Par.run(() -> BigMathPar.product(1, n + 1)));
        assertEquals(want, POOL.invoke(new Trees.ProductTask(1, n + 1, 500, ToomForkJoin::mul)));
        assertEquals(want, POOL.invoke(new Trees.ProductTask(1, n + 1, 500, BigInteger::parallelMultiply)));
    }

    @Test
    void piDigits() {
        int digits = 20_000;
        long terms = BigMath.terms(digits);
        Pqt seq = Trees.split(0, terms, BigInteger::multiply);
        Pqt par = Par.run(() -> BigMathPar.split(0, terms));
        Pqt fj = POOL.invoke(new Trees.SplitTask(0, terms, 64, ToomForkJoin::mul));
        assertEquals(seq, par);
        assertEquals(seq, fj);
        String pi = BigMath.piDigits(seq, digits, BigInteger::multiply).toString();
        assertTrue(pi.startsWith("314159265358979323846264338327950288419716939937510"));
        assertEquals(digits + 1, pi.length());
    }
}
