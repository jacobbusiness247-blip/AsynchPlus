package io.asyncplus;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ParTest {
    @BeforeAll
    static void setUp() {
        // 4 workers split as if over 2 sockets, to exercise cross-group stealing
        Par.setScheduler(new Scheduler(Topology.split(4, 2)));
    }

    @AfterAll
    static void tearDown() {
        Par.setPolicy(Par.Policy.LAZY);
    }

    static long fib(int n) {
        return n < 2 ? n : Par.bothLong(() -> fib(n - 1), () -> fib(n - 2), Long::sum);
    }

    static long fibBoxed(int n) {
        return n < 2 ? n : Par.both(() -> fibBoxed(n - 1), () -> fibBoxed(n - 2), Long::sum);
    }

    @ParameterizedTest
    @EnumSource(Par.Policy.class)
    void computesTheSameValueUnderEveryPolicy(Par.Policy p) {
        Par.setPolicy(p);
        for (int i = 0; i < 20; i++) {
            assertEquals(832040L, Par.run(() -> fib(30)));
            assertEquals(6765L, Par.run(() -> fibBoxed(20)));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Par.Policy.class, names = {"LAZY", "HEARTBEAT", "EAGER"})
    void spreadsWorkOverWorkersAndCreatesTasks(Par.Policy p) {
        Par.setPolicy(p);
        Par.resetTasksCreated();
        Set<String> threads = ConcurrentHashMap.newKeySet();
        long n = Par.run(() -> Par.reduce(1 << 16, i -> {
            threads.add(Thread.currentThread().getName());
            long h = i;
            for (int k = 0; k < 2000; k++) {
                h = h * 6364136223846793005L + 1442695040888963407L;
            }
            return h == 42 ? 0L : 1L;
        }, Long::sum));
        assertEquals(1 << 16, n);
        assertTrue(Par.tasksCreated() > 0, "no tasks were created");
        assertTrue(threads.size() > 1, "ran on one thread only: " + threads);
    }

    @ParameterizedTest
    @EnumSource(value = Par.Policy.class, names = {"LAZY", "HEARTBEAT", "EAGER", "NONE"})
    void propagatesExceptionsAndKeepsWorking(Par.Policy p) {
        Par.setPolicy(p);
        for (int i = 0; i < 50; i++) {
            int bad = i * 97 % 1000;
            assertThrows(IllegalArgumentException.class, () -> Par.run(() -> Par.reduce(1000, k -> {
                if (k == bad) {
                    throw new IllegalArgumentException("bad " + k);
                }
                return 1L;
            }, Long::sum)));
        }
        assertEquals(832040L, Par.run(() -> fib(30)));
    }

    @ParameterizedTest
    @EnumSource(value = Par.Policy.class, names = {"LAZY", "HEARTBEAT"})
    void manyConcurrentCallersShareTheScheduler(Par.Policy p) throws Exception {
        Par.setPolicy(p);
        Thread[] callers = new Thread[8];
        long[] out = new long[8];
        for (int i = 0; i < callers.length; i++) {
            int k = i;
            callers[i] = Thread.ofVirtual().start(() -> out[k] = Par.run(() -> fib(25)));
        }
        for (Thread t : callers) {
            t.join();
        }
        for (long v : out) {
            assertEquals(75025L, v);
        }
    }

    @org.junit.jupiter.api.Test
    void topologyParsesCpuLists() {
        assertEquals(6, Topology.parseList("0-3,8,10").length);
        assertEquals(2, Topology.split(5, 2).groups());
        assertEquals(3, Topology.split(5, 2).workers(0));
    }

    static long nestedSum(int depth, int width) {
        if (depth == 0) {
            return 1;
        }
        return Par.sumLong(0, width, i -> nestedSum(depth - 1, width));
    }

    @ParameterizedTest
    @EnumSource(Par.Policy.class)
    void sumLongSplitsLoopsCorrectlyUnderEveryPolicy(Par.Policy p) {
        Par.setPolicy(p);
        for (int r = 0; r < 5; r++) {
            assertEquals(1_000_000L * 999_999L / 2, Par.run(() -> Par.sumLong(0, 1_000_000, i -> (long) i)));
            assertEquals(6L * 6 * 6 * 6 * 6 * 6, Par.run(() -> nestedSum(6, 6)));
            assertEquals(0L, Par.run(() -> Par.sumLong(5, 5, i -> 1L)));
        }
    }

    @ParameterizedTest
    @EnumSource(value = Par.Policy.class, names = {"LAZY", "HEARTBEAT"})
    void sumLongSpreadsALoopOverWorkersAndPropagatesErrors(Par.Policy p) {
        Par.setPolicy(p);
        Set<String> threads = ConcurrentHashMap.newKeySet();
        long n = Par.run(() -> Par.sumLong(0, 1 << 16, i -> {
            threads.add(Thread.currentThread().getName());
            long h = i;
            for (int k = 0; k < 2000; k++) {
                h = h * 6364136223846793005L + 1442695040888963407L;
            }
            return h == 42 ? 0L : 1L;
        }));
        assertEquals(1 << 16, n);
        assertTrue(threads.size() > 1, "ran on one thread only: " + threads);
        assertThrows(IllegalStateException.class, () -> Par.run(() -> Par.sumLong(0, 1 << 16, i -> {
            if (i == 40_000) {
                throw new IllegalStateException("boom");
            }
            long h = i;
            for (int k = 0; k < 500; k++) {
                h = h * 31 + k;
            }
            return h;
        })));
        // the scheduler is still healthy afterwards
        assertEquals(832040L, Par.run(() -> fib(30)));
    }

    @org.junit.jupiter.api.Test
    void deepIsFalseOutsideWorkersAndAtTheTop() {
        assertTrue(!Par.deep());
        assertTrue(!Par.run(Par::deep));
    }
}
