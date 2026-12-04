package io.asyncplus.projects.p3hedge;

import java.util.List;

/**
 * Requirement: read {@code key} from the replicas. Ask the first replica; if it has not
 * answered after {@code hedgeDelayMillis}, also ask the next one, and so on. Return the
 * first answer and cancel the outstanding requests.
 */
public interface ReplicatedClient {
    String get(List<Replica> replicas, String key, long hedgeDelayMillis) throws Exception;
}
