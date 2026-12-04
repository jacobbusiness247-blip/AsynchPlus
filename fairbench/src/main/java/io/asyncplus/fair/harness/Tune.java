package io.asyncplus.fair.harness;

import io.asyncplus.fair.bank.*;
import io.asyncplus.fair.binarytrees.*;
import io.asyncplus.fair.uts.*;
import java.util.Arrays;

/**
 * Gives every parallel style the same tuning budget: each knob is tried at the same
 * candidate values and the median of 7 timed runs (after 3 warm-up runs) is reported.
 * Output: problem,style,knob,value,median_ms
 */
public final class Tune {
    interface Run {
        void run() throws Exception;
    }

    static double median(Run r) throws Exception {
        for (int i = 0; i < 3; i++) {
            r.run();
        }
        double[] t = new double[7];
        for (int i = 0; i < t.length; i++) {
            long t0 = System.nanoTime();
            r.run();
            t[i] = (System.nanoTime() - t0) / 1e6;
        }
        Arrays.sort(t);
        return t[3];
    }

    public static void main(String[] args) throws Exception {
        System.out.println("problem,style,knob,value,median_ms");
        if (args.length > 0 && args[0].equals("uts")) {
            tuneUts();
            System.exit(0);
        }
        for (int chunks : new int[] {4, 16, 64}) {
            for (BinaryTrees b : new BinaryTrees[] {new ClassicBinaryTrees(chunks), new ModernBinaryTrees(chunks),
                    new AsyncPlusBinaryTrees(chunks)}) {
                System.out.printf("binarytrees,%s,chunks,%d,%.1f%n", b.getClass().getSimpleName(), chunks,
                        median(() -> b.run(19)));
            }
        }
        tuneUts();
        Bank.Workload w = Bank.Workload.standard();
        for (int k : new int[] {4, 16, 64, 256}) {
            for (Bank b : new Bank[] {new ClassicBank(k), new ReferenceBank(k), new AsyncPlusBank(k)}) {
                String knob = b instanceof ClassicBank ? "tellers" : b instanceof ReferenceBank ? "shards" : "inFlight";
                System.out.printf("bank,%s,%s,%d,%.1f%n", b.getClass().getSimpleName(), knob, k, median(() -> b.run(w)));
            }
        }
        System.exit(0);
    }

    static void tuneUts() throws Exception {
        Uts.Params p = Uts.Params.standard();
        for (int budget : new int[] {1_000, 10_000, 100_000}) {
            for (Uts u : new Uts[] {new ClassicUts(budget, 2), new ModernUts(budget, 2), new AsyncPlusUts(budget, 2)}) {
                System.out.printf("uts,%s,budget,%d,%.1f%n", u.getClass().getSimpleName(), budget,
                        median(() -> u.count(p)));
            }
        }
        System.out.printf("uts,ReferenceUts,none,0,%.1f%n", median(() -> new ReferenceUts().count(p)));
        System.out.printf("uts,SequentialUts,none,0,%.1f%n", median(() -> new SequentialUts().count(p)));
    }
}
