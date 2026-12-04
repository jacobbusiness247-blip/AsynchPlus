package io.asyncplus.fair.rag;

import io.asyncplus.fair.common.Http;
import io.asyncplus.fair.common.MockServer;
import io.asyncplus.fair.common.MockServer.Profile;
import java.io.IOException;
import java.util.Arrays;
import java.util.stream.Collectors;

/** The index plus remote embedding, reranking and generation models over real HTTP. */
public final class RagWorld implements AutoCloseable {
    public final Index index;
    final MockServer server;

    public RagWorld(Index index, double scale) throws IOException {
        this.index = index;
        server = new MockServer()
                .endpoint("/embed", Profile.of(15 * scale), q -> q.get("q"))
                .endpoint("/rerank", Profile.of(30 * scale), q -> q.get("docs"))
                .endpoint("/generate", new Profile(250 * scale, 0.10, 4, 0, Integer.MAX_VALUE), q -> "gen:" + q.get("docs"))
                .start();
    }

    public MockServer server() {
        return server;
    }

    /** Remote embedding call; returns the vector for the query. */
    float[] embed(int q) throws IOException, InterruptedException {
        return index.embed(Integer.parseInt(Http.get(server.uri("/embed?q=" + q))));
    }

    /** Remote rerank of the merged hits; keeps the best 5 (the mock keeps the given order). */
    String rerank(Index.Hit[] hits) throws IOException, InterruptedException {
        String docs = Arrays.stream(hits).limit(5).map(h -> String.valueOf(h.doc())).collect(Collectors.joining("-"));
        return Http.get(server.uri("/rerank?docs=" + docs));
    }

    String generate(String docs) throws IOException, InterruptedException {
        return Http.get(server.uri("/generate?docs=" + docs));
    }

    @Override
    public void close() {
        server.close();
    }
}
