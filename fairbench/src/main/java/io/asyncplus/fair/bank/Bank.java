package io.asyncplus.fair.bank;

import java.util.SplittableRandom;

/**
 * Bank transfers with shared accounts (after Savina's Bank Transaction benchmark).
 * Each transfer first runs a CPU-bound fraud check outside any lock, then atomically
 * moves money between two accounts if the source has enough funds. Requirements: total
 * money is conserved, no balance goes negative, every transfer is either applied or
 * rejected exactly once.
 */
public interface Bank {
    Result run(Workload w) throws Exception;

    record Result(long[] balances, long applied, long rejected) {
        public long total() {
            long t = 0;
            for (long b : balances) {
                t += b;
            }
            return t;
        }
    }

    record Workload(int accounts, long initialBalance, int transfers, int maxAmount, int fraudWork, long seed) {
        public static Workload standard() {
            return new Workload(10_000, 1_000, 1_000_000, 400, 300, 7L);
        }

        public int from(int i) {
            return (int) Math.floorMod(rand(i, 1), accounts);
        }

        public int to(int i) {
            int f = from(i);
            int t = (int) Math.floorMod(rand(i, 2), accounts - 1);
            return t >= f ? t + 1 : t;
        }

        public long amount(int i) {
            return 1 + Math.floorMod(rand(i, 3), maxAmount);
        }

        private long rand(int i, int salt) {
            return new SplittableRandom(seed * 1_000_003L + i * 31L + salt).nextLong();
        }

        public long[] initialBalances() {
            long[] b = new long[accounts];
            java.util.Arrays.fill(b, initialBalance);
            return b;
        }
    }

    /** CPU work done before the transfer, outside any lock. Returns true (never flags) but cannot be optimised away. */
    static boolean fraudCheck(Workload w, int i) {
        long h = i * 0x9e3779b97f4a7c15L;
        for (int r = 0; r < w.fraudWork(); r++) {
            h ^= h << 13;
            h ^= h >>> 7;
            h ^= h << 17;
        }
        return h != 0x5bd1e995L;
    }
}
