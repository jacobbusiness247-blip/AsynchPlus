package io.asyncplus.fair.rag;

import static io.asyncplus.Async.*;

import io.asyncplus.Expr;
import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;

/** AsyncPlus: embed, then all shard searches in parallel on the CPU pool, rerank, generate with a deadline. */
public final class AsyncPlusRag implements Rag {
    @Override
    public String answer(RagWorld w, int q) {
        Expr<String> pipeline = call(() -> w.embed(q)).then(v -> {
            List<Expr<Index.Hit[]>> shards = IntStream.range(0, w.index.shards)
                    .mapToObj(s -> compute(() -> w.index.searchShard(s, v, K))).toList();
            return parList(shards).map(per -> Index.merge(per, K));
        }).then(hits -> call(() -> w.rerank(hits)))
          .then(docs -> call(() -> w.generate(docs)).timeout(Duration.ofMillis(GENERATE_MS), Rag.fallback(docs)));
        return pipeline.run();
    }
}
