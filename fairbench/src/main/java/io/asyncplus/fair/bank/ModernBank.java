package io.asyncplus.fair.bank;

import java.util.concurrent.atomic.LongAdder;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.IntStream;

/** Modern: a parallel stream over transfers, one ReentrantLock per account taken in id order. */
public final class ModernBank implements Bank {
    @Override
    public Result run(Workload w) {
        long[] bal = w.initialBalances();
        ReentrantLock[] locks = new ReentrantLock[w.accounts()];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new ReentrantLock();
        }
        LongAdder applied = new LongAdder();
        LongAdder rejected = new LongAdder();
        IntStream.range(0, w.transfers()).parallel().forEach(i -> {
            if (!Bank.fraudCheck(w, i)) {
                rejected.increment();
                return;
            }
            int from = w.from(i);
            int to = w.to(i);
            long amt = w.amount(i);
            ReentrantLock first = locks[Math.min(from, to)];
            ReentrantLock second = locks[Math.max(from, to)];
            first.lock();
            try {
                second.lock();
                try {
                    if (bal[from] >= amt) {
                        bal[from] -= amt;
                        bal[to] += amt;
                        applied.increment();
                    } else {
                        rejected.increment();
                    }
                } finally {
                    second.unlock();
                }
            } finally {
                first.unlock();
            }
        });
        return new Result(bal, applied.sum(), rejected.sum());
    }
}
