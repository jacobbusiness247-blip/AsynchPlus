package io.asyncplus.projects.p5crawler;

import io.asyncplus.projects.common.Executors2;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.Phaser;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;

/** Plain Java concurrent version: executor, semaphore, phaser and a concurrent set. */
public final class PlainJavaCrawler implements Crawler {
    private final ExecutorService executor = Executors2.IO;

    @Override
    public Set<Integer> crawl(Web web, int maxDepth, int maxConcurrent, long deadlineMillis) throws Exception {
        Set<Integer> seen = ConcurrentHashMap.newKeySet();
        Set<Integer> fetched = ConcurrentHashMap.newKeySet();
        Semaphore permits = new Semaphore(maxConcurrent);
        Phaser outstanding = new Phaser(1);
        ConcurrentLinkedQueue<Future<?>> tasks = new ConcurrentLinkedQueue<>();
        AtomicBoolean stopped = new AtomicBoolean();
        seen.add(0);
        submit(web, 0, 0, maxDepth, seen, fetched, permits, outstanding, tasks, stopped);
        try {
            outstanding.awaitAdvanceInterruptibly(outstanding.arrive(), deadlineMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            // deadline reached: stop everything that is still queued or running
        } finally {
            // Tasks can still be added while we cancel, so first tell every task to stop.
            stopped.set(true);
            outstanding.forceTermination();
            for (Future<?> f : tasks) {
                f.cancel(true);
            }
            for (Future<?> f : tasks) {
                try {
                    f.get();
                } catch (Exception ignored) {
                    // cancelled or failed; we only wait for it to stop
                }
            }
        }
        return Set.copyOf(fetched);
    }

    private void submit(Web web, int page, int depth, int maxDepth, Set<Integer> seen, Set<Integer> fetched,
                        Semaphore permits, Phaser outstanding, ConcurrentLinkedQueue<Future<?>> tasks,
                        AtomicBoolean stopped) {
        if (outstanding.register() < 0) {
            return; // crawl already terminated
        }
        tasks.add(executor.submit(() -> {
            try {
                permits.acquire();
                List<Integer> links;
                try {
                    if (stopped.get()) {
                        return;
                    }
                    links = web.fetch(page);
                } finally {
                    permits.release();
                }
                fetched.add(page);
                if (depth < maxDepth) {
                    for (int link : links) {
                        if (seen.add(link)) {
                            submit(web, link, depth + 1, maxDepth, seen, fetched, permits, outstanding, tasks,
                                    stopped);
                        }
                    }
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } finally {
                outstanding.arriveAndDeregister();
            }
        }));
    }
}
