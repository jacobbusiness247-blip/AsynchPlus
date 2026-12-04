package io.asyncplus.projects.p3hedge;

import io.asyncplus.projects.common.Executors2;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Plain Java concurrent version with a completion service. */
public final class PlainJavaClient implements ReplicatedClient {
    @Override
    public String get(List<Replica> replicas, String key, long hedgeDelayMillis) throws Exception {
        CompletionService<String> cs = new ExecutorCompletionService<>(Executors2.IO);
        List<Future<String>> started = new ArrayList<>();
        ExecutionException lastError = null;
        int failed = 0;
        try {
            for (int next = 0; ; ) {
                if (next < replicas.size()) {
                    Replica r = replicas.get(next++);
                    started.add(cs.submit(() -> r.get(key)));
                }
                Future<String> done = next < replicas.size()
                        ? cs.poll(hedgeDelayMillis, TimeUnit.MILLISECONDS)
                        : cs.take();
                if (done == null) {
                    continue; // nobody answered within the hedge delay: ask the next replica
                }
                try {
                    return done.get();
                } catch (ExecutionException e) {
                    lastError = e;
                    if (++failed == replicas.size()) {
                        throw lastError;
                    }
                }
            }
        } finally {
            for (Future<String> f : started) {
                f.cancel(true);
            }
        }
    }
}
