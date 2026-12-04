package io.asyncplus.fair.agents;

import io.asyncplus.fair.common.Http;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.StructuredTaskScope;
import java.util.concurrent.TimeoutException;

/** Modern (structured): StructuredTaskScope on virtual threads; every scope cancels what it started. */
public final class StructuredAgent implements Agent {
    private static final Semaphore MODEL = new Semaphore(MODEL_CONCURRENCY);

    @Override
    public String answer(AgentWorld w, int q) throws Exception {
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            var task = scope.fork(() -> run(w, q));
            try {
                scope.joinUntil(Instant.now().plusMillis(DEADLINE_MS));
            } catch (TimeoutException e) {
                return "timeout";
            }
            scope.throwIfFailed();
            return task.get();
        }
    }

    private String run(AgentWorld w, int q) throws Exception {
        String[] tools = model(() -> w.plan(q)).split(",");
        List<StructuredTaskScope.Subtask<String>> sums = new ArrayList<>();
        try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
            for (String t : tools) {
                sums.add(scope.fork(() -> {
                    String r = tool(w, t, q);
                    return model(() -> w.summarize(r));
                }));
            }
            scope.join().throwIfFailed();
        }
        StringBuilder sb = new StringBuilder();
        sums.forEach(s -> sb.append(s.get()).append(';'));
        return hedged(w, q) + "|" + sb;
    }

    private String tool(AgentWorld w, String t, int q) throws InterruptedException {
        for (int attempt = 0; attempt < 2; attempt++) {
            try (var scope = new StructuredTaskScope.ShutdownOnFailure()) {
                var call = scope.fork(() -> w.tool(t, q));
                scope.joinUntil(Instant.now().plusMillis(TOOL_TIMEOUT_MS));
                if (call.state() == StructuredTaskScope.Subtask.State.SUCCESS) {
                    return call.get();
                }
            } catch (TimeoutException e) {
                // retry
            }
        }
        return "n/a";
    }

    private String hedged(AgentWorld w, int q) throws Exception {
        try (var scope = new StructuredTaskScope.ShutdownOnSuccess<String>()) {
            scope.fork(() -> model(() -> w.answer(q, false)));
            scope.fork(() -> {
                Thread.sleep(HEDGE_MS);
                return model(() -> w.answer(q, true));
            });
            scope.join();
            return scope.result();
        }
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
