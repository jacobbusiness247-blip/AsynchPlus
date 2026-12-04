package io.asyncplus.fair.bank;

import static io.asyncplus.Async.atomic;
import static io.asyncplus.Async.compute;
import static io.asyncplus.Async.forEach;
import static io.asyncplus.Async.ifThen;
import static io.asyncplus.Async.of;

import io.asyncplus.Guards;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.IntStream;

/**
 * AsyncPlus with the Atomic Expression: same per-transfer expression as {@link AsyncPlusBank},
 * but the two-account update is a short synchronous critical section ({@code atomic}) instead
 * of two asynchronous one-permit Limiters. Isolates the cost of the async lock.
 */
public final class AsyncPlusAtomicBank implements Bank {
    private final int inFlight;

    public AsyncPlusAtomicBank(int inFlight) {
        this.inFlight = inFlight;
    }

    @Override
    public Result run(Workload w) {
        long[] bal = w.initialBalances();
        Guards guards = new Guards(w.accounts());
        LongAdder applied = new LongAdder();
        LongAdder rejected = new LongAdder();
        forEach(IntStream.range(0, w.transfers()).boxed().toList(), inFlight, i -> {
            int from = w.from(i);
            int to = w.to(i);
            long amt = w.amount(i);
            return ifThen(compute(() -> Bank.fraudCheck(w, i)), atomic(guards, from, to, () -> {
                boolean ok = bal[from] >= amt;
                if (ok) {
                    bal[from] -= amt;
                    bal[to] += amt;
                }
                return ok;
            }), of(false)).map(ok -> {
                (ok ? applied : rejected).increment();
                return ok;
            });
        }).run();
        return new Result(bal, applied.sum(), rejected.sum());
    }
}
