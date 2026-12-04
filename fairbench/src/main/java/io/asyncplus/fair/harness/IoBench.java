package io.asyncplus.fair.harness;

import io.asyncplus.fair.Styles;
import io.asyncplus.fair.agents.*;
import io.asyncplus.fair.common.LoadGenerator;
import io.asyncplus.fair.common.MockServer;
import io.asyncplus.fair.fanout.*;
import io.asyncplus.fair.rag.*;
import java.util.List;

/**
 * I/O problems (9, 10, 11) under open-loop load against real HTTP services on localhost.
 * Each style gets a warm-up run, then a measured run; between styles the server is left
 * to drain. Also measures, for the agent problem under a tight deadline, how many model
 * calls are still running right after every agent has returned.
 *
 * Args: [scale] where scale multiplies request counts (default 1).
 */
public final class IoBench {
    public static void main(String[] args) throws Exception {
        double scale = args.length > 0 ? Double.parseDouble(args[0]) : 1.0;
        System.out.println(LoadGenerator.Stats.header() + ",server_calls");
        try (Backend backend = new Backend(1.0)) {
            for (Gateway g : shuffled(Styles.gateways(), 1)) {
                runOne("fanout", g, backend.server(), 300, (int) (3_000 * scale),
                        i -> g.page(backend, i % 1000, i % 500, 60, 400) != null);
            }
        }
        try (AgentWorld world = new AgentWorld(1.0, 64)) {
            for (Agent a : shuffled(Styles.agents(), 2)) {
                runOne("agents", a, world.server(), 25, (int) (400 * scale),
                        i -> a.answer(world, i).startsWith("answer:"));
            }
        }
        try (RagWorld rag = new RagWorld(Index.standard(), 1.0)) {
            for (Rag r : shuffled(Styles.rags(), 3)) {
                runOne("rag", r, rag.server(), 40, (int) (600 * scale),
                        i -> !r.answer(rag, i).isEmpty());
            }
        }
        deadlineLeak();
        System.exit(0);
    }

    static void runOne(String problem, Object style, MockServer server, double rate, int n,
                       LoadGenerator.Request req) throws Exception {
        LoadGenerator.run(rate, Math.max(50, n / 4), req); // warm-up
        drain(server);
        server.resetCounters();
        LoadGenerator.Stats s = LoadGenerator.run(rate, n, req);
        System.out.println(s.csv(problem, Styles.name(style)) + "," + server.requests());
        drain(server);
    }

    /**
     * Agents with a deadline far shorter than the work: every agent times out. Reports the
     * model and tool calls still in flight 50 ms after the last agent returned (work that
     * was not cancelled), and total calls made.
     */
    static void deadlineLeak() throws Exception {
        System.out.println();
        System.out.println("problem,style,agents,timeouts,calls_made,calls_running_50ms_after_return,ms_until_idle");
        try (AgentWorld world = new AgentWorld(10.0, 10_000)) {
            for (Agent a : List.of(new ClassicAgent(), new ModernAgent(), new StructuredAgent(), new AsyncPlusAgent())) {
                drain(world.server());
                world.server().resetCounters();
                int agents = 100;
                java.util.concurrent.atomic.AtomicInteger timeouts = new java.util.concurrent.atomic.AtomicInteger();
                try (var ex = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
                    for (int i = 0; i < agents; i++) {
                        int q = i;
                        ex.execute(() -> {
                            try {
                                if ("timeout".equals(a.answer(world, q))) {
                                    timeouts.incrementAndGet();
                                }
                            } catch (Exception ignored) {
                                // not expected
                            }
                        });
                    }
                }
                Thread.sleep(50);
                int running = world.server().inFlight();
                long t0 = System.nanoTime();
                drain(world.server());
                long idleMs = (System.nanoTime() - t0) / 1_000_000 + 50;
                System.out.printf("agents_deadline,%s,%d,%d,%d,%d,%d%n", Styles.name(a), agents, timeouts.get(),
                        world.server().requests(), running, idleMs);
            }
        }
    }

    /** Style order is shuffled (fixed seed) so no style always runs last on the warmest JVM. */
    static <T> List<T> shuffled(List<T> in, long seed) {
        List<T> l = new java.util.ArrayList<>(in);
        java.util.Collections.shuffle(l, new java.util.Random(seed));
        return l;
    }

    static void drain(MockServer s) throws InterruptedException {
        long t0 = System.nanoTime();
        while (s.inFlight() > 0 && System.nanoTime() - t0 < 30_000_000_000L) {
            Thread.sleep(1);
        }
        Thread.sleep(200);
    }
}
