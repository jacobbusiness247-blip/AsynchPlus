package io.asyncplus.fair.rag;

import java.util.ArrayList;
import java.util.List;

/** Sequential: shards searched one after another; generation waited for in full. */
public final class SequentialRag implements Rag {
    @Override
    public String answer(RagWorld w, int q) throws Exception {
        float[] v = w.embed(q);
        List<Index.Hit[]> per = new ArrayList<>();
        for (int s = 0; s < w.index.shards; s++) {
            per.add(w.index.searchShard(s, v, K));
        }
        String docs = w.rerank(Index.merge(per, K));
        long t0 = System.nanoTime();
        String g = w.generate(docs);
        return System.nanoTime() - t0 > GENERATE_MS * 1_000_000 ? Rag.fallback(docs) : g;
    }
}
