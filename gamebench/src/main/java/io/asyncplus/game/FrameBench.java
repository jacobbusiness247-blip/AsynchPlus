package io.asyncplus.game;

import java.lang.management.ManagementFactory;
import java.util.Arrays;

/**
 * Runs the crowd simulation frame by frame with one engine and prints one CSV row: frame time
 * percentiles, frames over the 16.67 ms budget (60 fps), and how many cores were busy on average.
 *
 * <p>Settings (system properties): {@code engine} (sequential, typical, expert, artemis,
 * artemis-asyncplus, asyncplus), {@code cores}, {@code agents} (50000), {@code clusters} (3),
 * {@code hot} (0.7, share of agents in clusters), {@code warmup} (200 frames), {@code frames}
 * (600), {@code budget} (true: low-priority AI is shed once {@code aiBudgetMs} of the frame has
 * passed), {@code aiBudgetMs} (10).</p>
 */
public final class FrameBench {
    static final double FRAME_MS = 1000.0 / 60;

    private FrameBench() {
    }

    public static Engine engine(String name, World w, int cores) {
        return switch (name) {
            case "sequential" -> new SequentialEngine();
            case "typical" -> new TypicalEngine(cores);
            case "expert" -> new ExpertEngine(cores);
            case "artemis" -> new ArtemisEngine(w, false, cores);
            case "artemis-asyncplus" -> new ArtemisEngine(w, true, cores);
            case "asyncplus" -> new AsyncPlusEngine(cores);
            case "asyncplus-fused" -> new AsyncPlusEngine(cores, true);
            case "expert-fused" -> new ExpertEngine(cores, true);
            default -> throw new IllegalArgumentException("unknown engine " + name);
        };
    }

    /** One frame: shared sequential bookkeeping, then the engine's four systems. */
    public static void frame(World w, Engine e, long aiBudgetNanos) {
        long start = System.nanoTime();
        w.beginFrame(e::parallelChunks);
        w.aiDeadline = w.budgeted ? start + aiBudgetNanos : Long.MAX_VALUE;
        e.runSystems(w);
        w.endFrame();
        if (!e.retargetsInline()) {
            Systems.endOfFrame(w);
        }
    }

    public static void main(String[] args) throws Exception {
        String name = System.getProperty("engine", "asyncplus");
        int cores = Integer.getInteger("cores", Runtime.getRuntime().availableProcessors());
        int agents = Integer.getInteger("agents", 50_000);
        int clusters = Integer.getInteger("clusters", 3);
        double hot = Double.parseDouble(System.getProperty("hot", "0.7"));
        int warmup = Integer.getInteger("warmup", 200);
        int frames = Integer.getInteger("frames", 600);
        boolean budget = Boolean.getBoolean("budget");
        long aiBudget = (long) (Double.parseDouble(System.getProperty("aiBudgetMs", "10")) * 1e6);
        boolean header = Boolean.getBoolean("header");

        World w = new World(agents, clusters, hot, 42);
        w.budgeted = budget;
        w.sorted = Boolean.getBoolean("sorted");
        w.noAlloc = Boolean.getBoolean("noAlloc");
        w.simd = Boolean.getBoolean("simd");
        w.parGrid = Boolean.getBoolean("parGrid");
        w.prioritized = Boolean.getBoolean("priority");
        w.parDeadline = Boolean.getBoolean("parDeadline");
        if (w.simd && !w.sorted) {
            throw new IllegalArgumentException("simd needs sorted=true");
        }
        var os = (com.sun.management.OperatingSystemMXBean) ManagementFactory.getOperatingSystemMXBean();
        double[] ms = new double[frames];
        long shed = 0, lowPri = 0;
        try (Engine e = engine(name, w, cores)) {
            for (int f = 0; f < warmup; f++) {
                frame(w, e, aiBudget);
            }
            System.gc();
            long cpu0 = os.getProcessCpuTime(), wall0 = System.nanoTime();
            for (int f = 0; f < frames; f++) {
                long t0 = System.nanoTime();
                frame(w, e, aiBudget);
                ms[f] = (System.nanoTime() - t0) / 1e6;
                if (budget) {
                    shed += w.shedCount();
                    for (int i = 0; i < w.n; i++) {
                        lowPri += w.lowPriority(i) ? 1 : 0;
                    }
                }
            }
            long wall = System.nanoTime() - wall0;
            long cpu = os.getProcessCpuTime() - cpu0;
            double busy = (double) cpu / Math.max(1, wall);
            // the shed bookkeeping above runs outside the frame timer but inside the CPU window;
            // subtract nothing: it is one thread and small next to the frame
            double[] sorted = ms.clone();
            Arrays.sort(sorted);
            int missed = 0;
            double sum = 0;
            for (double v : ms) {
                missed += v > FRAME_MS ? 1 : 0;
                sum += v;
            }
            if (header) {
                System.out.println("engine,cores,agents,budget,sorted,noalloc,simd,mean_ms,p50_ms,p95_ms,p99_ms,max_ms,missed_16ms,frames,busy_cores,shed_pct_of_low_priority,checksum");
            }
            System.out.printf("%s,%d,%d,%s,%s,%s,%s,%.2f,%.2f,%.2f,%.2f,%.2f,%d,%d,%.2f,%.1f,%d%n",
                    e.name(), cores, agents, budget, w.sorted, w.noAlloc, w.simd, sum / frames, pct(sorted, 50), pct(sorted, 95), pct(sorted, 99),
                    sorted[frames - 1], missed, frames, busy, lowPri == 0 ? 0.0 : 100.0 * shed / lowPri,
                    budget ? 0 : w.checksum());
        }
        System.exit(0);
    }

    static double pct(double[] sorted, double p) {
        int k = (int) Math.ceil(p / 100 * sorted.length) - 1;
        return sorted[Math.max(0, Math.min(sorted.length - 1, k))];
    }
}
