package io.asyncplus;

import static io.asyncplus.Async.*;
import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class AsyncTest {

    static <T> Expr<T> slow(long ms, T value) {
        return call(() -> {
            Thread.sleep(ms);
            return value;
        });
    }

    static long millis(Runnable r) {
        long t0 = System.nanoTime();
        r.run();
        return (System.nanoTime() - t0) / 1_000_000;
    }

    @Test
    void literal() {
        assertEquals(3, of(3).run());
    }

    @Test
    void seqRunsInOrderAndReturnsPair() {
        List<String> order = Collections.synchronizedList(new ArrayList<>());
        Expr<String> a = call(() -> { Thread.sleep(50); order.add("a"); return "a"; });
        Expr<String> b = call(() -> { order.add("b"); return "b"; });
        assertEquals(Pair.of("a", "b"), seq(a, b).run());
        assertEquals(List.of("a", "b"), order);
    }

    @Test
    void parRunsInParallel() {
        long t = millis(() -> assertEquals(Pair.of(1, 2), par(slow(200, 1), slow(200, 2)).run()));
        assertTrue(t < 350, "par took " + t + " ms");
    }

    @Test
    void seqIsSequential() {
        long t = millis(() -> seq(slow(150, 1), slow(150, 2)).run());
        assertTrue(t >= 290, "seq took " + t + " ms");
    }

    @Test
    void plusIsConcurrent() {
        long t = millis(() -> assertEquals(5, slow(200, 2).plus(slow(200, 3)).run()));
        assertTrue(t < 350, "plus took " + t + " ms");
    }

    @Test
    void arithmetic() {
        assertEquals(6, times(of(2), of(3)).run());
        assertEquals(-1, minus(of(2), of(3)).run());
        assertEquals(2L, div(of(7L), of(3L)).run());
        assertEquals(1, mod(of(7), of(3)).run());
        assertEquals(-4.0, negate(of(4.0)).run());
        assertEquals(10, sum(of(1), of(2), of(3), of(4)).run());
    }

    @Test
    void raceReturnsFirstAndCancelsLoser() throws Exception {
        CountDownLatch started = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        CountDownLatch loserDone = new CountDownLatch(1);
        Expr<Integer> loser = call(() -> {
            started.countDown();
            try {
                Thread.sleep(5_000);
                return 1;
            } catch (InterruptedException e) {
                interrupted.set(true);
                throw e;
            } finally {
                loserDone.countDown();
            }
        });
        Expr<Integer> winner = call(() -> {
            started.await();
            Thread.sleep(20);
            return 2;
        });
        long t = millis(() -> assertEquals(2, loser.race(winner).run()));
        assertTrue(t < 1000);
        assertTrue(loserDone.await(2, TimeUnit.SECONDS));
        assertTrue(interrupted.get(), "losing branch was not interrupted");
    }

    @Test
    void raceIgnoresFailureIfOtherSucceeds() {
        Expr<Integer> bad = call(() -> { throw new IOException("boom"); });
        assertEquals(7, race(bad, slow(50, 7)).run());
    }

    @Test
    void raceFailsWhenBothFail() {
        Expr<Integer> bad1 = Async.fail(new IllegalStateException("one"));
        Expr<Integer> bad2 = Async.fail(new IllegalStateException("two"));
        assertThrows(IllegalStateException.class, () -> race(bad1, bad2).run());
    }

    @Test
    void checkedExceptionsAreWrapped() {
        Expr<Integer> bad = call(() -> { throw new IOException("io"); });
        AsyncException e = assertThrows(AsyncException.class, bad::run);
        assertInstanceOf(IOException.class, e.getCause());
    }

    @Test
    void parFailsFastAndCancelsSibling() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        Expr<Integer> longOne = call(() -> {
            try {
                Thread.sleep(5_000);
                return 1;
            } catch (InterruptedException e) {
                interrupted.set(true);
                throw e;
            } finally {
                done.countDown();
            }
        });
        Expr<Integer> bad = call(() -> { Thread.sleep(30); throw new IllegalStateException("x"); });
        long t = millis(() -> assertThrows(IllegalStateException.class, () -> par(longOne, bad).run()));
        assertTrue(t < 1000);
        assertTrue(done.await(2, TimeUnit.SECONDS));
        assertTrue(interrupted.get());
    }

    @Test
    void timeoutWithFallback() {
        assertEquals(0, slow(2_000, 5).timeout(Duration.ofMillis(50), 0).run());
        assertEquals(5, slow(10, 5).timeout(Duration.ofMillis(1_000), 0).run());
    }

    @Test
    void timeoutThrows() {
        assertThrows(AsyncTimeoutException.class, () -> slow(2_000, 5).timeout(Duration.ofMillis(50)).run());
    }

    @Test
    void timerDoesNotHoldThreads() {
        List<Expr<Integer>> timers = IntStream.range(0, 10_000)
                .mapToObj(i -> timer(Duration.ofMillis(100), i)).toList();
        long t = millis(() -> assertEquals(10_000, parList(timers).run().size()));
        assertTrue(t < 3_000);
    }

    @Test
    void ifThenEvaluatesOnlyOneBranch() {
        AtomicInteger elseRuns = new AtomicInteger();
        Expr<String> e = ifThen(eq(of(2), of(2)), of("yes"), call(() -> { elseRuns.incrementAndGet(); return "no"; }));
        assertEquals("yes", e.run());
        assertEquals(0, elseRuns.get());
        assertEquals("no", ifThen(eq(of(1), of(2)), of("yes"), of("no")).run());
    }

    @Test
    void firstAndSecond() {
        Expr<Pair<Integer, String>> p = par(of(1), of("x"));
        assertEquals(1, first(p).run());
        assertEquals("x", second(p).run());
    }

    @Test
    void letAndRead() {
        Var<Integer> x = Var.named("x");
        Expr<Integer> prog = seqList(let(x, of(20)), read(x).plus(of(1)));
        assertEquals(21, prog.run());
    }

    @Test
    void readBeforeLetFails() {
        Var<Integer> x = Var.named("x");
        assertThrows(AsyncException.class, () -> read(x).run());
    }

    @Test
    void scopesAreIsolated() {
        Var<Integer> x = Var.named("x");
        Expr<Integer> prog = seqList(let(x, of(1)), scope(let(x, of(2))), read(x));
        assertEquals(1, prog.run());
    }

    @Test
    void eachRunHasItsOwnVariables() {
        Var<Integer> x = Var.named("x");
        Expr<Integer> prog = seqList(let(x, call(() -> 5)), read(x));
        assertEquals(5, prog.run());
        assertThrows(AsyncException.class, () -> read(x).run());
    }

    @Test
    void whileLoop() {
        Var<Integer> i = Var.named("i");
        Expr<Integer> prog = seqList(
                let(i, of(0)),
                whileDo(lt(read(i), of(10_000)), let(i, read(i).plus(of(1)))),
                read(i));
        assertEquals(10_000, prog.run());
    }

    @Test
    void whileLoopWithAsyncBody() {
        AtomicInteger n = new AtomicInteger();
        Expr<Integer> count = whileDo(call(() -> n.get() < 5), call(n::incrementAndGet));
        assertEquals(5, count.run());
    }

    @Test
    void matchSelectsCase() {
        Expr<String> e = match(of(2), Map.of(1, of("one"), 2, of("two")), of("other"));
        assertEquals("two", e.run());
        assertEquals("other", match(of(9), Map.of(1, of("one")), of("other")).run());
    }

    @Test
    void forEachKeepsOrder() {
        List<Integer> out = forEach(List.of(3, 1, 2), i -> slow(i * 30L, i * 10)).run();
        assertEquals(List.of(30, 10, 20), out);
    }

    @Test
    void forEachRespectsConcurrencyLimit() {
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        List<Integer> items = IntStream.range(0, 40).boxed().toList();
        List<Integer> out = forEach(items, 4, i -> call(() -> {
            int a = active.incrementAndGet();
            peak.accumulateAndGet(a, Math::max);
            Thread.sleep(10);
            active.decrementAndGet();
            return i;
        })).run();
        assertEquals(items, out);
        assertTrue(peak.get() <= 4, "peak " + peak.get());
    }

    @Test
    void andShortCircuitsConcurrently() {
        long t = millis(() -> assertFalse(and(slow(3_000, true), slow(20, false)).run()));
        assertTrue(t < 1_000);
        long t2 = millis(() -> assertTrue(or(slow(3_000, false), slow(20, true)).run()));
        assertTrue(t2 < 1_000);
        assertTrue(and(of(true), of(true)).run());
        assertFalse(or(of(false), of(false)).run());
    }

    @Test
    void tryCatchRecovers() {
        Expr<Integer> bad = call(() -> { throw new IOException("x"); });
        assertEquals(-1, tryCatch(bad, e -> of(-1)).run());
        assertEquals(-2, bad.recover(e -> -2).run());
    }

    @Test
    void retry() {
        AtomicInteger attempts = new AtomicInteger();
        Expr<Integer> flaky = call(() -> {
            if (attempts.incrementAndGet() < 3) {
                throw new IOException("flaky");
            }
            return 42;
        });
        assertEquals(42, flaky.retry(3).run());
        assertEquals(3, attempts.get());
    }

    @Test
    void hedgeStartsBackupOnlyAfterDelay() {
        AtomicInteger backupStarts = new AtomicInteger();
        Expr<String> fastPrimary = slow(10, "primary");
        Expr<String> backup = call(() -> { backupStarts.incrementAndGet(); return "backup"; });
        assertEquals("primary", hedge(Duration.ofMillis(200), List.of(fastPrimary, backup)).run());
        assertEquals(0, backupStarts.get());
        assertEquals("backup", hedge(Duration.ofMillis(30), List.of(slow(2_000, "primary"), backup)).run());
    }

    @Test
    void cancellingRunAsyncStopsWork() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicBoolean interrupted = new AtomicBoolean();
        var f = call(() -> {
            try {
                Thread.sleep(5_000);
                return 1;
            } catch (InterruptedException e) {
                interrupted.set(true);
                throw e;
            } finally {
                done.countDown();
            }
        }).runAsync();
        Thread.sleep(50);
        f.cancel(true);
        assertTrue(done.await(2, TimeUnit.SECONDS));
        assertTrue(interrupted.get());
    }

    @Test
    void cancelledRaceStopsSequentialChain() throws Exception {
        AtomicInteger secondStepRuns = new AtomicInteger();
        Expr<Integer> chain = slow(100, 1).then(v -> call(() -> secondStepRuns.incrementAndGet()));
        assertEquals(0, chain.race(of(0)).run());
        Thread.sleep(250);
        assertEquals(0, secondStepRuns.get());
    }

    @Test
    void deferBuildsLazily() {
        assertEquals(832040, fib(30).run());
    }

    static Expr<Integer> fib(int n) {
        if (n < 20) {
            return of(seqFib(n));
        }
        return defer(() -> fib(n - 1).plus(fib(n - 2)));
    }

    static int seqFib(int n) {
        return n < 2 ? n : seqFib(n - 1) + seqFib(n - 2);
    }

    @Test
    void thesisExampleFoo() {
        // Chapter 3: Foo returns doWorkA + doWorkB, or 0 if it takes longer than the timeout.
        Expr<Integer> doWorkA = slow(50, 2);
        Expr<Integer> doWorkB = slow(50, 3);
        Expr<Integer> sequential = seq(doWorkA, doWorkB).map(p -> p.first() + p.second());
        Expr<Integer> parallel = doWorkA.plus(doWorkB);
        Expr<Integer> timer = timer(Duration.ofMillis(500), 0);
        assertEquals(5, sequential.race(timer).run());
        assertEquals(5, parallel.race(timer).run());
        assertEquals(0, seq(slow(400, 2), slow(400, 3)).map(p -> p.first() + p.second())
                .race(timer).run());
    }

    @Test
    void expressionsAreReusable() {
        AtomicInteger runs = new AtomicInteger();
        Expr<Integer> e = call(runs::incrementAndGet);
        e.run();
        e.run();
        assertEquals(2, runs.get());
    }

    @Test
    void manyConcurrentLeaves() {
        List<Expr<Integer>> leaves = IntStream.range(0, 20_000).mapToObj(i -> slow(50, 1)).toList();
        long t = millis(() -> assertEquals(20_000, reduce(leaves, 0, Integer::sum).run()));
        assertTrue(t < 5_000, "took " + t);
    }

    @Test
    void limiterCapsConcurrencyWithoutThreads() {
        Limiter limiter = new Limiter(3);
        AtomicInteger active = new AtomicInteger();
        AtomicInteger peak = new AtomicInteger();
        List<Expr<Integer>> jobs = IntStream.range(0, 30).mapToObj(i -> limit(limiter, call(() -> {
            int a = active.incrementAndGet();
            peak.accumulateAndGet(a, Math::max);
            Thread.sleep(10);
            active.decrementAndGet();
            return i;
        }))).toList();
        assertEquals(30, parList(jobs).run().size());
        assertTrue(peak.get() <= 3, "peak " + peak.get());
        // permits are returned after a cancelled race
        assertEquals(0, race(limit(limiter, slow(2_000, 1)), of(0)).run());
        assertEquals(30, parList(jobs).run().size());
    }

    @Test
    void sharedEvaluatesOncePerRun() {
        AtomicInteger calls = new AtomicInteger();
        Expr<Integer> user = slow(30, 1).map(v -> calls.incrementAndGet()).shared();
        Expr<Integer> prog = combine(user, user.plus(of(1)), user.map(u -> u * 10), (a, b, c) -> a + b + c);
        assertEquals(1 + 2 + 10, prog.run());
        assertEquals(1, calls.get());
        prog.run();
        assertEquals(2, calls.get());
    }

    @Test
    void combineSix() {
        assertEquals(21, combine(of(1), of(2), of(3), of(4), of(5), of(6),
                (a, b, c, d, e, f) -> a + b + c + d + e + f).run());
    }
}
