package io.asyncplus.fair.rag;

import io.asyncplus.fair.common.Cf;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

/** Modern: a parallel stream over shards and a cancellable CompletableFuture with completeOnTimeout for generation. */
public final class ModernRag implements Rag {
    private static final ExecutorService VT = Executors.newVirtualThreadPerTaskExecutor();

    @Override
    public String answer(RagWorld w, int q) throws Exception {
        float[] v = w.embed(q);
        var per = IntStream.range(0, w.index.shards).parallel()
                .mapToObj(s -> w.index.searchShard(s, v, K)).toList();
        String docs = w.rerank(Index.merge(per, K));
        CompletableFuture<String> gen = Cf.async(() -> w.generate(docs), VT);
        String result = gen.copy().completeOnTimeout(Rag.fallback(docs), GENERATE_MS, TimeUnit.MILLISECONDS).join();
        gen.cancel(true); // interrupts generation if it is still running
        return result;
    }
}
