package io.asyncplus.fair.bank;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import io.asyncplus.Limiter;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.IntStream;

/**
 * AsyncPlus as it is: the dissertation's model has no shared mutable state, so each
 * account is guarded by a one-permit Limiter (an asynchronous mutex that holds no thread),
 * taken in id order. The fraud check is a CPU leaf; up to {@code inFlight} transfers run
 * at once.
 */
public final class AsyncPlusBank implements Bank {
    private final int inFlight;

    public AsyncPlusBank(int inFlight) {
        this.inFlight = inFlight;
    }

    @Override
    public Result run(Workload w) {
        long[] bal = w.initialBalances();
        Limiter[] locks = new Limiter[w.accounts()];
        for (int i = 0; i < locks.length; i++) {
            locks[i] = new Limiter(1);
        }
        LongAdder applied = new LongAdder();
        LongAdder rejected = new LongAdder();
        forEach(IntStream.range(0, w.transfers()).boxed().toList(), inFlight, i -> {
            int from = w.from(i);
            int to = w.to(i);
            long amt = w.amount(i);
            Expr<Boolean> apply = limit(locks[Math.min(from, to)], limit(locks[Math.max(from, to)], defer(() -> {
                boolean ok = bal[from] >= amt;
                if (ok) {
                    bal[from] -= amt;
                    bal[to] += amt;
                }
                return of(ok);
            })));
            return ifThen(compute(() -> Bank.fraudCheck(w, i)), apply, of(false))
                    .map(ok -> {
                        (ok ? applied : rejected).increment();
                        return ok;
                    });
        }).run();
        return new Result(bal, applied.sum(), rejected.sum());
    }
}
