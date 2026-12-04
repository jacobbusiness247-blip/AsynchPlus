package io.asyncplus.bench;

import io.asyncplus.projects.common.Sim;
import io.asyncplus.projects.p3hedge.*;
import io.asyncplus.projects.p5crawler.*;
import java.io.PrintStream;
import java.util.List;
import java.util.Set;

/**
 * Measurements JMH does not cover: replica calls per request for the hedging project,
 * pages crawled before a fixed deadline, and simulated calls still running afterwards.
 */
public final class ExtraMetrics {
    private ExtraMetrics() {
    }

    public static void main(String[] args) throws Exception {
        PrintStream out = System.out;
        out.println("metric,impl,value");
        List<ReplicatedClient> clients = List.of(new SequentialClient(), new PlainJavaClient(), new AsyncPlusClient());
        for (ReplicatedClient c : clients) {
            for (int i = 0; i < 200; i++) {
                c.get(P3HedgeBench.REPLICAS, "warm", 8);
            }
            int n = 2_000;
            Thread.sleep(100);
            Sim.resetCalls();
            for (int i = 0; i < n; i++) {
                c.get(P3HedgeBench.REPLICAS, "k" + i, 8);
            }
            out.printf("p3_calls_per_request,%s,%.3f%n", name(c), Sim.calls() / (double) n);
        }
        List<Crawler> crawlers = List.of(new SequentialCrawler(), new PlainJavaCrawler(), new AsyncPlusCrawler());
        Web big = new Web(50_000, 6, 5.0, 0.05, 8.0);
        for (Crawler c : crawlers) {
            c.crawl(big, 3, 64, 300); // warm-up
            drain();
            Thread.sleep(2_000);
            long sum = 0;
            long worstDrain = 0;
            for (int r = 0; r < 5; r++) {
                Set<Integer> pages = c.crawl(big, 20, 64, 1_000);
                sum += pages.size();
                worstDrain = Math.max(worstDrain, drain());
                Thread.sleep(1_000);
            }
            out.printf("p5_pages_in_1s,%s,%d%n", name(c), sum / 5);
            out.printf("p5_ms_until_all_calls_stopped_after_return,%s,%d%n", name(c), worstDrain);
        }
        System.exit(0);
    }

    /** Milliseconds until no simulated call is running any more. */
    private static long drain() throws InterruptedException {
        long t0 = System.nanoTime();
        while (Sim.inFlight() > 0 && System.nanoTime() - t0 < 5_000_000_000L) {
            Thread.sleep(0, 200_000);
        }
        return (System.nanoTime() - t0) / 1_000_000;
    }

    private static String name(Object o) {
        return o.getClass().getSimpleName();
    }
}
