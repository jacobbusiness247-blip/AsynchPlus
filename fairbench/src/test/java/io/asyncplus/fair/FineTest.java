package io.asyncplus.fair;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import io.asyncplus.Par;
import io.asyncplus.fair.fine.Fork;
import io.asyncplus.fair.fine.PlainPar;
import io.asyncplus.fair.fine.Problems;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** The compiler-step output (PlainPar) and the fine-grained problems compute the sequential results. */
class FineTest {
    @Test
    void generatedParallelCodeMatchesSequential() {
        assertEquals(Problems.fibSeq(27), (long) Par.run(() -> PlainPar.fib(27)));
        Problems.Node tree = Problems.randomTree(1 << 14, 3L);
        assertEquals(Problems.evalSeq(tree), (long) Par.run(() -> PlainPar.eval(tree)));
        assertEquals(Problems.evalSeq(tree), (long) Par.run(() -> PlainPar.weight(tree)));
        assertEquals(io.asyncplus.fair.fine.Plain.depth(tree), (int) Par.run(() -> PlainPar.depth(tree)));
        assertEquals(io.asyncplus.fair.fine.Plain.show(tree), Par.run(() -> PlainPar.show(tree)));
        java.util.List<Problems.Node> forest = java.util.List.of(tree, Problems.randomTree(5000, 3L), Problems.randomTree(77, 4L));
        assertEquals(io.asyncplus.fair.fine.Plain.totalWeight(forest), (long) Par.run(() -> PlainPar.totalWeight(forest)));
        long[][] rows = new long[300][];
        java.util.SplittableRandom rnd = new java.util.SplittableRandom(1);
        for (int k = 0; k < rows.length; k++) {
            rows[k] = rnd.longs(1 + rnd.nextInt(500), -1_000_000, 1_000_000).toArray();
        }
        long[][] expectRows = java.util.Arrays.stream(rows).map(long[]::clone).toArray(long[][]::new);
        io.asyncplus.fair.fine.Plain.normalizeAll(expectRows);
        Par.run(() -> {
            PlainPar.normalizeAll(rows);
            return null;
        });
        assertArrayEquals(expectRows, rows);
        double[] ma = io.asyncplus.fair.fine.Strassen.random(256, 5L);
        double[] mb = io.asyncplus.fair.fine.Strassen.random(256, 6L);
        double[] naive = io.asyncplus.fair.fine.Strassen.naive(ma, mb, 256);
        assertArrayEquals(naive, io.asyncplus.fair.fine.Strassen.multiply(ma, mb, 256));
        assertArrayEquals(naive, Par.run(() -> io.asyncplus.fair.fine.StrassenPar.multiply(ma, mb, 256)));
        assertArrayEquals(naive, io.asyncplus.fair.fine.Strassen.multiplyTopLevel(ma, mb, 256));
        assertArrayEquals(naive, io.asyncplus.fair.fine.Strassen.multiplyForkJoin(ma, mb, 256, 128,
                java.util.concurrent.ForkJoinPool.commonPool()));
        int[] data = Problems.randomInts(1 << 16, 2L);
        int[] expect = data.clone();
        Arrays.sort(expect);
        int[] tmp = new int[data.length];
        Par.run(() -> {
            PlainPar.sort(data, tmp, 0, data.length);
            return null;
        });
        assertArrayEquals(expect, data);
        assertEquals(Problems.queensSeq(10, 0, 0, 0, 0), (long) Par.run(() -> PlainPar.queens(10, 0, 0, 0, 0)));
        assertEquals(Problems.queensSeq(11, 0, 0, 0, 0), (long) Par.run(() -> PlainPar.queensBits(11, 0, 0, 0, 0)));
        assertEquals(io.asyncplus.fair.fine.Plain.queensSeq(10, 0, 0, 0, 0), Problems.queensSeq(10, 0, 0, 0, 0));
    }

    @Test
    void everyForkStyleComputesTheSameAnswers() {
        for (Fork f : new Fork[] {Fork.SEQ, Fork.PAR, Fork.PAR_FJ, new Fork.ForkJoin(4), new Fork.Typical(16, 4)}) {
            assertEquals(Problems.fibSeq(24), (long) f.run(() -> Problems.fib(f, 24, 0)));
            assertEquals(Problems.queensSeq(9, 0, 0, 0, 0), (long) f.run(() -> Problems.queens(f, 9, 0)));
            Problems.Node tree = Problems.randomTree(4096, 5L);
            assertEquals(Problems.evalSeq(tree), (long) f.run(() -> Problems.eval(f, tree, 0)));
        }
        assertEquals(Problems.fibSeq(24), Par.run(() -> Problems.fibPar(24)));
    }
}
