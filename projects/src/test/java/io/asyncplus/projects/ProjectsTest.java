package io.asyncplus.projects;

import static org.junit.jupiter.api.Assertions.*;

import io.asyncplus.projects.common.Sim;
import io.asyncplus.projects.p1foo.*;
import io.asyncplus.projects.p2aggregator.*;
import io.asyncplus.projects.p3hedge.*;
import io.asyncplus.projects.p4divide.*;
import io.asyncplus.projects.p5crawler.*;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/**
 * Correctness and stress tests: every implementation of every project must give the
 * specified answer, repeatedly, and leave no work running behind.
 */
class ProjectsTest {

    static List<Foo> foos() {
        return List.of(new SequentialFoo(), new ThreadsAndLocksFoo(), new PlainJavaFoo(),
                new PlainJavaFooParallel(), new AsyncPlusFoo(), new AsyncPlusFooParallel());
    }

    @ParameterizedTest
    @MethodSource("foos")
    void p1ReturnsSumWhenFast(Foo foo) throws Exception {
        for (int i = 0; i < 200; i++) {
            assertEquals(5, foo.foo(new io.asyncplus.projects.p1foo.Services(1, 1), 500));
        }
    }

    @ParameterizedTest
    @MethodSource("foos")
    void p1ReturnsZeroOnTimeout(Foo foo) throws Exception {
        long t0 = System.nanoTime();
        assertEquals(0, foo.foo(new io.asyncplus.projects.p1foo.Services(150, 150), 100));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        if (!(foo instanceof SequentialFoo)) {
            assertTrue(ms < 140, foo.getClass().getSimpleName() + " returned after " + ms + " ms");
        }
        awaitNoInFlight(foo.getClass().getSimpleName());
    }

    static List<PageBuilder> pageBuilders() {
        return List.of(new SequentialPageBuilder(), new PlainJavaPageBuilder(), new AsyncPlusPageBuilder());
    }

    @ParameterizedTest
    @MethodSource("pageBuilders")
    void p2BuildsCorrectPage(PageBuilder b) throws Exception {
        io.asyncplus.projects.p2aggregator.Services fast = new io.asyncplus.projects.p2aggregator.Services(0.2, 0, 1);
        for (int i = 0; i < 300; i++) {
            ProductPage p = b.build(fast, 3, 10 + i % 5, 1_000);
            int productId = 10 + i % 5;
            assertEquals("Product " + productId, p.name());
            assertEquals((100 + productId % 50) * 0.9, p.price(), 1e-9);
            assertEquals(productId % 7, p.stock());
            assertEquals(List.of("great", "ok"), p.reviews());
            assertEquals(3, p.recommendations().size());
        }
    }

    @ParameterizedTest
    @MethodSource("pageBuilders")
    void p2FallsBackWhenOptionalPartsAreSlow(PageBuilder b) throws Exception {
        io.asyncplus.projects.p2aggregator.Services slow = new io.asyncplus.projects.p2aggregator.Services(3, 0, 1); // reviews ~36 ms, recommendations ~30 ms + user
        ProductPage p = b.build(slow, 1, 10, 5);
        assertEquals(List.of(), p.reviews());
        assertEquals(List.of(), p.recommendations());
        assertEquals("Product 10", p.name());
    }

    static List<ReplicatedClient> clients() {
        return List.of(new SequentialClient(), new PlainJavaClient(), new AsyncPlusClient());
    }

    @ParameterizedTest
    @MethodSource("clients")
    void p3ReturnsValue(ReplicatedClient c) throws Exception {
        List<Replica> replicas = List.of(new Replica(0, 2, 0.1, 10), new Replica(1, 2, 0.1, 10),
                new Replica(2, 2, 0.1, 10));
        for (int i = 0; i < 300; i++) {
            assertEquals("k" + i + "@v1", c.get(replicas, "k" + i, 3));
        }
        awaitNoInFlight(c.getClass().getSimpleName());
    }

    @ParameterizedTest
    @MethodSource("clients")
    void p3HedgesAroundSlowPrimary(ReplicatedClient c) throws Exception {
        if (c instanceof SequentialClient) {
            return; // the sequential client does not hedge by design
        }
        List<Replica> replicas = List.of(new Replica(0, 300, 0, 1), new Replica(1, 5, 0, 1));
        long t0 = System.nanoTime();
        assertEquals("x@v1", c.get(replicas, "x", 10));
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 150, "took " + ms);
        awaitNoInFlight(c.getClass().getSimpleName());
    }

    static List<Sorter> sorters() {
        return List.of(new SequentialSorter(), new PlainJavaSorter(), new AsyncPlusSorter());
    }

    @ParameterizedTest
    @MethodSource("sorters")
    void p4Sorts(Sorter s) {
        Random r = new Random(42);
        for (int n : new int[] {0, 1, 100, 8_192, 8_193, 300_000}) {
            int[] a = r.ints(n).toArray();
            int[] expected = a.clone();
            Arrays.sort(expected);
            s.sort(a);
            assertArrayEquals(expected, a);
        }
    }

    static List<TreeEvaluator> evaluators() {
        return List.of(new SequentialTreeEvaluator(), new PlainJavaTreeEvaluator(), new AsyncPlusTreeEvaluator());
    }

    @ParameterizedTest
    @MethodSource("evaluators")
    void p4EvaluatesTree(TreeEvaluator e) {
        for (long seed = 0; seed < 5; seed++) {
            ExprTree t = ExprTree.random(2_000, 200, seed);
            assertEquals(TreeEvaluator.evalSequential(t), e.eval(t));
        }
    }

    static List<Crawler> crawlers() {
        return List.of(new SequentialCrawler(), new PlainJavaCrawler(), new AsyncPlusCrawler());
    }

    @ParameterizedTest
    @MethodSource("crawlers")
    void p5CrawlsEverythingReachable(Crawler c) throws Exception {
        Web web = new Web(400, 4, 0.2, 0, 1);
        int depth = 3;
        Set<Integer> expected = reachable(web, depth);
        for (int i = 0; i < 20; i++) {
            assertEquals(expected, c.crawl(web, depth, 16, 60_000));
        }
    }

    @ParameterizedTest
    @MethodSource("crawlers")
    void p5StopsAtDeadline(Crawler c) throws Exception {
        Web web = new Web(5_000, 6, 20, 0, 1);
        long t0 = System.nanoTime();
        Set<Integer> got = c.crawl(web, 10, 32, 150);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(ms < 300, c.getClass().getSimpleName() + " took " + ms);
        assertFalse(got.isEmpty());
        assertTrue(got.size() < 5_000);
        awaitNoInFlight(c.getClass().getSimpleName());
    }

    /** Shortest-path BFS: the pages within {@code depth} links of page 0. */
    static Set<Integer> reachable(Web web, int depth) {
        Map<Integer, Integer> dist = new HashMap<>();
        ArrayDeque<Integer> q = new ArrayDeque<>();
        dist.put(0, 0);
        q.add(0);
        while (!q.isEmpty()) {
            int p = q.poll();
            if (dist.get(p) == depth) {
                continue;
            }
            for (int l : web.links(p)) {
                if (!dist.containsKey(l)) {
                    dist.put(l, dist.get(p) + 1);
                    q.add(l);
                }
            }
        }
        return dist.keySet();
    }

    static void awaitNoInFlight(String who) throws InterruptedException {
        for (int i = 0; i < 100 && Sim.inFlight() > 0; i++) {
            Thread.sleep(2);
        }
        assertEquals(0, Sim.inFlight(), who + " left simulated calls running");
    }
}
