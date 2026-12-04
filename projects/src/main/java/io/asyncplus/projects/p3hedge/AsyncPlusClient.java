package io.asyncplus.projects.p3hedge;

import static io.asyncplus.Async.*;

import java.time.Duration;
import java.util.List;

/** AsyncPlus version: one hedge expression over the replica reads. */
public final class AsyncPlusClient implements ReplicatedClient {
    @Override
    public String get(List<Replica> replicas, String key, long hedgeDelayMillis) {
        return hedge(Duration.ofMillis(hedgeDelayMillis),
                replicas.stream().map(r -> call(() -> r.get(key))).toList()).run();
    }
}
