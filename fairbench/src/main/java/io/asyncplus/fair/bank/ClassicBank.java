package io.asyncplus.fair.bank;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/** Classic: teller threads in a fixed pool; synchronized on both accounts, in id order. */
public final class ClassicBank implements Bank {
    private final int tellers;

    public ClassicBank(int tellers) {
        this.tellers = tellers;
    }

    @Override
    public Result run(Workload w) throws Exception {
        long[] bal = w.initialBalances();
        Object[] locks = new Object[w.accounts()];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Object();
        }
        AtomicLong applied = new AtomicLong();
        AtomicLong rejected = new AtomicLong();
        ExecutorService pool = Executors.newFixedThreadPool(tellers);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int t = 0; t < tellers; t++) {
                int teller = t;
                futures.add(pool.submit(() -> {
                    for (int i = teller; i < w.transfers(); i += tellers) {
                        if (!Bank.fraudCheck(w, i)) {
                            rejected.incrementAndGet();
                            continue;
                        }
                        int from = w.from(i);
                        int to = w.to(i);
                        long amt = w.amount(i);
                        Object first = locks[Math.min(from, to)];
                        Object second = locks[Math.max(from, to)];
                        synchronized (first) {
                            synchronized (second) {
                                if (bal[from] >= amt) {
                                    bal[from] -= amt;
                                    bal[to] += amt;
                                    applied.incrementAndGet();
                                } else {
                                    rejected.incrementAndGet();
                                }
                            }
                        }
                    }
                }));
            }
            for (Future<?> f : futures) {
                f.get();
            }
        } finally {
            pool.shutdownNow();
        }
        return new Result(bal, applied.get(), rejected.get());
    }
}
