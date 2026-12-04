package io.asyncplus.fair.agents;

import io.asyncplus.fair.common.Http;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Classic: a cached platform-thread pool, futures with timed gets, and a semaphore for the model limit. */
public final class ClassicAgent implements Agent {
    private static final ExecutorService POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "classic-agent");
        t.setDaemon(true);
        return t;
    });
    private static final Semaphore MODEL = new Semaphore(MODEL_CONCURRENCY);

    @Override
    public String answer(AgentWorld w, int q) throws Exception {
        Tasks started = new Tasks();
        Future<String> whole = POOL.submit(() -> run(w, q, started));
        started.add(whole);
        try {
            return whole.get(DEADLINE_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return "timeout";
        } finally {
            started.close();
        }
    }

    /** The tasks one agent started; once closed, any task added later is cancelled at once. */
    static final class Tasks extends ArrayList<Future<?>> {
        private boolean closed;

        @Override
        public synchronized boolean add(Future<?> f) {
            if (closed) {
                f.cancel(true);
                return false;
            }
            return super.add(f);
        }

        @Override
        public synchronized boolean addAll(java.util.Collection<? extends Future<?>> fs) {
            fs.forEach(this::add);
            return true;
        }

        synchronized void close() {
            closed = true;
            forEach(f -> f.cancel(true));
        }
    }

    private String run(AgentWorld w, int q, Tasks started) throws Exception {
        String[] tools = model(() -> w.plan(q)).split(",");
        List<Future<String>> summaries = new ArrayList<>();
        for (String t : tools) {
            Future<String> f = submit(started, () -> {
                String result = tool(w, t, q, started);
                return model(() -> w.summarize(result));
            });
            summaries.add(f);
        }
        StringBuilder sums = new StringBuilder();
        for (Future<String> f : summaries) {
            sums.append(f.get()).append(';');
        }
        return hedgedAnswer(w, q, started) + "|" + sums;
    }

    private String tool(AgentWorld w, String t, int q, Tasks started) throws InterruptedException {
        for (int attempt = 0; attempt < 2; attempt++) {
            Future<String> f = submit(started, () -> w.tool(t, q));
            try {
                return f.get(TOOL_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException | ExecutionException e) {
                f.cancel(true);
            }
        }
        return "n/a";
    }

    private String hedgedAnswer(AgentWorld w, int q, Tasks started) throws Exception {
        java.util.concurrent.CompletionService<String> cs = new java.util.concurrent.ExecutorCompletionService<>(POOL);
        List<Future<String>> mine = new ArrayList<>();
        mine.add(cs.submit(() -> model(() -> w.answer(q, false))));
        started.addAll(mine);
        try {
            Future<String> first = cs.poll(HEDGE_MS, TimeUnit.MILLISECONDS);
            if (first == null) {
                Future<String> backup = cs.submit(() -> model(() -> w.answer(q, true)));
                mine.add(backup);
                started.add(backup);
                first = cs.take();
            }
            try {
                return first.get();
            } catch (ExecutionException e) {
                if (mine.size() == 1) {
                    throw e;
                }
                return cs.take().get();
            }
        } finally {
            for (Future<String> f : mine) {
                f.cancel(true);
            }
        }
    }

    private static <T> Future<T> submit(Tasks started, java.util.concurrent.Callable<T> c) {
        Future<T> f = POOL.submit(c);
        started.add(f);
        return f;
    }

    private static String model(SequentialAgent.Call c) throws Exception {
        MODEL.acquire();
        try {
            while (true) {
                try {
                    return c.run();
                } catch (Http.HttpError e) {
                    if (e.status != 429) {
                        throw e;
                    }
                    Thread.sleep(20);
                }
            }
        } finally {
            MODEL.release();
        }
    }
}
