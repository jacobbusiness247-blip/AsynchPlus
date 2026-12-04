package io.asyncplus.fair.rag;

/**
 * Requirement for query {@code q}: embed it (remote), search every shard for the top
 * {@code K} hits (CPU), merge to the global top K, rerank (remote), then generate an
 * answer (remote). If generation has not finished within {@code GENERATE_MS}, answer with
 * "passages:" plus the reranked document ids instead, and cancel generation.
 */
public interface Rag {
    int K = 10;
    long GENERATE_MS = 500;

    String answer(RagWorld w, int q) throws Exception;

    static String fallback(String docs) {
        return "passages:" + docs;
    }
}
