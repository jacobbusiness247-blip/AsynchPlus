package io.asyncplus.fair.common;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Measures how many threads actually run at the same time, for any style, with no change
 * to the code under test. A sampler thread reads every Java thread's CPU time every
 * {@code intervalMs}; a thread counts as busy in an interval if it used at least half of it.
 * Reports the peak and mean number of busy threads, and how many distinct threads did any
 * work. (JVM-internal threads such as GC and JIT are not Java threads and are not counted.)
 */
public final class ThreadUsage implements AutoCloseable {
    public record Result(int peakBusy, double meanBusy, int threadsThatWorked, int samples) {
    }

    private final ThreadMXBean mx = ManagementFactory.getThreadMXBean();
    private final long intervalNanos;
    private final Thread sampler;
    private volatile boolean running = true;
    private int peak;
    private long busySum;
    private int samples;
    private final Set<Long> worked = new HashSet<>();

    public ThreadUsage(double intervalMs) {
        this.intervalNanos = (long) (intervalMs * 1e6);
        mx.setThreadCpuTimeEnabled(true);
        sampler = new Thread(this::loop, "thread-usage-sampler");
        sampler.setDaemon(true);
        sampler.setPriority(Thread.MAX_PRIORITY);
        sampler.start();
    }

    private void loop() {
        long self = Thread.currentThread().threadId();
        Map<Long, Long> last = new HashMap<>();
        long lastWall = System.nanoTime();
        while (running) {
            java.util.concurrent.locks.LockSupport.parkNanos(intervalNanos);
            long now = System.nanoTime();
            long wall = now - lastWall;
            lastWall = now;
            int busy = 0;
            for (long id : mx.getAllThreadIds()) {
                if (id == self) {
                    continue;
                }
                long cpu = mx.getThreadCpuTime(id);
                if (cpu < 0) {
                    continue;
                }
                Long prev = last.put(id, cpu);
                if (prev != null && cpu - prev >= wall / 2) {
                    busy++;
                    worked.add(id);
                }
            }
            synchronized (this) {
                if (samples > 0 || busy > 0) {
                    peak = Math.max(peak, busy);
                    busySum += busy;
                    samples++;
                }
            }
        }
    }

    public synchronized Result result() {
        return new Result(peak, samples == 0 ? 0 : (double) busySum / samples, worked.size(), samples);
    }

    @Override
    public void close() throws InterruptedException {
        running = false;
        sampler.join();
    }
}
