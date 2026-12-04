package io.asyncplus.fair.bank;

import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.IntStream;

/**
 * Reference approach: Savina's actor model. Accounts are split into shards; each shard is
 * an actor with a mailbox processed by one task at a time, so no locks are needed. A
 * transfer is a debit message to the source shard, which on success sends a credit
 * message to the destination shard.
 */
public final class ReferenceBank implements Bank {
    private final int shards;

    public ReferenceBank(int shards) {
        this.shards = shards;
    }

    /** A minimal actor: a mailbox drained by at most one pool task at a time. */
    private static final class Actor {
        private final ConcurrentLinkedQueue<Runnable> mailbox = new ConcurrentLinkedQueue<>();
        private final AtomicBoolean scheduled = new AtomicBoolean();
        private final ExecutorService pool;

        Actor(ExecutorService pool) {
            this.pool = pool;
        }

        void send(Runnable msg) {
            mailbox.add(msg);
            if (scheduled.compareAndSet(false, true)) {
                pool.execute(this::drain);
            }
        }

        private void drain() {
            int n = 0;
            Runnable m;
            while (n++ < 256 && (m = mailbox.poll()) != null) {
                m.run();
            }
            scheduled.set(false);
            if (!mailbox.isEmpty() && scheduled.compareAndSet(false, true)) {
                pool.execute(this::drain);
            }
        }
    }

    @Override
    public Result run(Workload w) throws InterruptedException {
        long[] bal = w.initialBalances();
        ExecutorService pool = ForkJoinPool.commonPool();
        Actor[] actors = new Actor[shards];
        for (int s = 0; s < shards; s++) {
            actors[s] = new Actor(pool);
        }
        LongAdder applied = new LongAdder();
        LongAdder rejected = new LongAdder();
        CountDownLatch done = new CountDownLatch(w.transfers());
        IntStream.range(0, w.transfers()).parallel().forEach(i -> {
            if (!Bank.fraudCheck(w, i)) {
                rejected.increment();
                done.countDown();
                return;
            }
            int from = w.from(i);
            int to = w.to(i);
            long amt = w.amount(i);
            actors[from % shards].send(() -> {
                if (bal[from] >= amt) {
                    bal[from] -= amt;
                    actors[to % shards].send(() -> {
                        bal[to] += amt;
                        applied.increment();
                        done.countDown();
                    });
                } else {
                    rejected.increment();
                    done.countDown();
                }
            });
        });
        done.await();
        return new Result(bal, applied.sum(), rejected.sum());
    }
}
