package io.asyncplus.fair.bank;

import static io.asyncplus.Async.parFor;

import io.asyncplus.Guards;
import java.util.concurrent.atomic.LongAdder;

/**
 * AsyncPlus with Parallel For and guarded updates: transfers run in chunks (one CPU leaf
 * per chunk, so expression overhead is paid per chunk), and each two-account update is a
 * short critical section on {@link Guards}, taken in a global order.
 */
public final class AsyncPlusParForBank implements Bank {
    private final int grain;

    public AsyncPlusParForBank(int grain) {
        this.grain = grain;
    }

    @Override
    public Result run(Workload w) throws Exception {
        long[] bal = w.initialBalances();
        Guards guards = new Guards(w.accounts());
        LongAdder applied = new LongAdder();
        LongAdder rejected = new LongAdder();
        parFor(w.transfers(), grain, i -> {
            if (!Bank.fraudCheck(w, i)) {
                rejected.increment();
                return;
            }
            int from = w.from(i);
            int to = w.to(i);
            long amt = w.amount(i);
            try {
                boolean ok = guards.locked(from, to, () -> {
                    if (bal[from] < amt) {
                        return false;
                    }
                    bal[from] -= amt;
                    bal[to] += amt;
                    return true;
                });
                (ok ? applied : rejected).increment();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).run();
        return new Result(bal, applied.sum(), rejected.sum());
    }
}
