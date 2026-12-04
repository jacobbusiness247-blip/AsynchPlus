package io.asyncplus.projects.p3hedge;

import java.util.List;

/** Plain Java without concurrency: always read from the first replica and wait. */
public final class SequentialClient implements ReplicatedClient {
    @Override
    public String get(List<Replica> replicas, String key, long hedgeDelayMillis) throws Exception {
        return replicas.get(0).get(key);
    }
}
