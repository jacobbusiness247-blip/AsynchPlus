package io.asyncplus.fair.agents;

import io.asyncplus.fair.common.Http;
import io.asyncplus.fair.common.MockServer;
import io.asyncplus.fair.common.MockServer.Profile;
import java.io.IOException;
import java.util.List;

/**
 * The services an AI agent talks to, over real HTTP: a planner model, a summariser model,
 * two answer-model endpoints (primary and backup), and four tools. Model latency is
 * time-to-first-token plus generation time, with a heavy tail; tools fail 5% of the time;
 * the model provider rate-limits at {@code modelCap} concurrent calls (HTTP 429).
 */
public final class AgentWorld implements AutoCloseable {
    public static final List<String> TOOLS = List.of("search", "db", "calc", "weather");
    final MockServer server;

    public AgentWorld(double scale, int modelCap) throws IOException {
        Profile model = new Profile(120 * scale, 0.05, 4, 0, modelCap);
        server = new MockServer()
                .endpoint("/llm/plan", model, q -> planFor(Integer.parseInt(q.get("q"))))
                .endpoint("/llm/summarize", new Profile(80 * scale, 0.05, 4, 0, modelCap), q -> "sum(" + q.get("text") + ")")
                .endpoint("/llm/answer", new Profile(200 * scale, 0.10, 4, 0, modelCap), q -> "answer:" + q.get("q"))
                .endpoint("/llm/answer-backup", new Profile(220 * scale, 0.10, 4, 0, modelCap), q -> "answer:" + q.get("q"))
                .endpoint("/tool/search", new Profile(60 * scale, 0.05, 6, 0.05, Integer.MAX_VALUE), q -> "s" + q.get("q"))
                .endpoint("/tool/db", new Profile(30 * scale, 0.05, 6, 0.05, Integer.MAX_VALUE), q -> "d" + q.get("q"))
                .endpoint("/tool/calc", new Profile(10 * scale, 0.05, 6, 0.05, Integer.MAX_VALUE), q -> "c" + q.get("q"))
                .endpoint("/tool/weather", new Profile(40 * scale, 0.05, 6, 0.05, Integer.MAX_VALUE), q -> "w" + q.get("q"))
                .start();
    }

    /** Every question uses 3 or 4 of the tools, chosen deterministically. */
    static String planFor(int q) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < TOOLS.size(); i++) {
            if (i < 3 || q % 2 == 0) {
                sb.append(sb.isEmpty() ? "" : ",").append(TOOLS.get((i + q) % TOOLS.size()));
            }
        }
        return sb.toString();
    }

    public MockServer server() {
        return server;
    }

    String plan(int q) throws IOException, InterruptedException {
        return Http.get(server.uri("/llm/plan?q=" + q));
    }

    String tool(String name, int q) throws IOException, InterruptedException {
        return Http.get(server.uri("/tool/" + name + "?q=" + q));
    }

    String summarize(String text) throws IOException, InterruptedException {
        return Http.get(server.uri("/llm/summarize?text=" + text));
    }

    String answer(int q, boolean backup) throws IOException, InterruptedException {
        return Http.get(server.uri((backup ? "/llm/answer-backup" : "/llm/answer") + "?q=" + q));
    }

    @Override
    public void close() {
        server.close();
    }
}
