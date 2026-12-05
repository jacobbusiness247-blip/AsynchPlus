package io.asyncplus;

import static io.asyncplus.Async.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicIntegerArray;
import org.junit.jupiter.api.Test;

/** Tests for the scheduler and evaluation changes of the speed-fix round. */
class SpeedFixesTest {

    @Test
    void dequeHandsEveryJobOutExactlyOnce() throws Exception {
        WorkDeque d = new WorkDeque();
        int total = 200_000;
        AtomicIntegerArray seen = new AtomicIntegerArray(total);
        AtomicBoolean stop = new AtomicBoolean();
        List<Thread> thieves = new ArrayList<>();
        for (int t = 0; t < 3; t++) {
            Thread th = new Thread(() -> {
                while (!stop.get()) {
                    Scheduler.Job j = d.steal();
                    if (j != null) {
                        j.run();
                    }
                }
            });
            th.start();
            thieves.add(th);
        }
        int pushed = 0;
        while (pushed < total) {
            for (int k = 0; k < 8 && pushed < total; k++) {
                int id = pushed;
                if (d.push(new Scheduler.RunJob(() -> seen.incrementAndGet(id)))) {
                    pushed++;
                }
            }
            for (int k = 0; k < 3; k++) {
                Scheduler.Job j = d.pop();
                if (j != null) {
                    j.run();
                }
            }
        }
        Scheduler.Job j;
        while ((j = d.pop()) != null) {
            j.run();
        }
        stop.set(true);
        for (Thread th : thieves) {
            th.join();
        }
        for (int i = 0; i < total; i++) {
            assertEquals(1, seen.get(i), "job " + i);
        }
    }

    @Test
    void cpuLeavesRunOnParWorkers() {
        List<Expr<Boolean>> leaves = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            leaves.add(compute(() -> Thread.currentThread() instanceof Scheduler.Worker));
        }
        for (boolean onWorker : parList(leaves).runAsync().join()) {
            assertTrue(onWorker);
        }
    }

    @Test
    void directProgramStillOverlapsIndependentIo() {
        List<Expr<Integer>> calls = new ArrayList<>();
        for (int i = 0; i < 16; i++) {
            calls.add(defer(() -> call(() -> {
                Thread.sleep(50);
                return 1;
            })));
        }
        Expr<Integer> program = sum(calls);
        long t0 = System.nanoTime();
        assertEquals(16, program.run());
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 400, "16 calls of 50 ms ran one after another: " + ms + " ms");
    }

    @Test
    void directCombineFailsFastAndCancelsSibling() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Expr<Integer> longOne = defer(() -> call(() -> {
            try {
                Thread.sleep(5_000);
                return 1;
            } catch (InterruptedException e) {
                interrupted.set(true);
                throw e;
            } finally {
                done.countDown();
            }
        }));
        Expr<Integer> bad = defer(() -> call(() -> {
            Thread.sleep(30);
            throw new IllegalStateException("x");
        }));
        long t0 = System.nanoTime();
        assertThrows(IllegalStateException.class, () -> combine(longOne, bad, Integer::sum).run());
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1_000);
        assertTrue(done.await(2, TimeUnit.SECONDS));
        assertTrue(interrupted.get());
    }

    @Test
    void wideOperatorsEvaluateDirectlyAndCorrectly() {
        Var<Integer> x = Var.named("x");
        Expr<Integer> program = seqList(let(x, compute(() -> 20)),
                ifThen(gt(read(x), of(10)),
                        combine(read(x), of(1), of(2), (a, b, c) -> a + b + c),
                        of(-1)));
        assertEquals(23, program.run());
        assertEquals(List.of(1, 2, 3, 4, 5), parList(of(1), of(2), of(3), compute(() -> 4), of(5)).run());
    }

    @Test
    void slowLoopIterationsAreSharedWithIdleWorkers() {
        // 64 iterations of ~2 ms: with checks every 32 iterations, one worker would run most of them
        Scheduler s = Par.scheduler();
        if (s.parallelism() < 2) {
            return;
        }
        AtomicInteger[] perWorker = new AtomicInteger[s.parallelism()];
        for (int i = 0; i < perWorker.length; i++) {
            perWorker[i] = new AtomicInteger();
        }
        long sum = Par.run(() -> Par.sumLong(0, 64, i -> {
            long end = System.nanoTime() + 2_000_000;
            while (System.nanoTime() < end) {
                Thread.onSpinWait();
            }
            perWorker[((Scheduler.Worker) Thread.currentThread()).index].incrementAndGet();
            return i;
        }));
        assertEquals(63L * 64 / 2, sum);
        int busiest = 0;
        for (AtomicInteger c : perWorker) {
            busiest = Math.max(busiest, c.get());
        }
        assertTrue(busiest < 48, "one worker ran " + busiest + " of 64 slow iterations");
    }
}
