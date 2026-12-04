package io.asyncplus.fair.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Classic: a fixed CPU pool for shard search, a cached pool for remote calls, timed get for generation. */
public final class ClassicRag implements Rag {
    private static final ExecutorService CPU = Executors.newFixedThreadPool(
            Runtime.getRuntime().availableProcessors(), r -> {
                Thread t = new Thread(r, "classic-rag-cpu");
                t.setDaemon(true);
                return t;
            });
    private static final ExecutorService IO = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "classic-rag-io");
        t.setDaemon(true);
        return t;
    });

    @Override
    public String answer(RagWorld w, int q) throws Exception {
        float[] v = w.embed(q);
        List<Future<Index.Hit[]>> futures = new ArrayList<>();
        for (int s = 0; s < w.index.shards; s++) {
            int shard = s;
            futures.add(CPU.submit(() -> w.index.searchShard(shard, v, K)));
        }
        List<Index.Hit[]> per = new ArrayList<>();
        for (Future<Index.Hit[]> f : futures) {
            per.add(f.get());
        }
        String docs = w.rerank(Index.merge(per, K));
        Future<String> gen = IO.submit(() -> w.generate(docs));
        try {
            return gen.get(GENERATE_MS, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            gen.cancel(true);
            return Rag.fallback(docs);
        }
    }
}
