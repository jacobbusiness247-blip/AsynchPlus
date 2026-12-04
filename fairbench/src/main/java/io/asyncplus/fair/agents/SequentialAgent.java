package io.asyncplus.fair.agents;

import io.asyncplus.fair.common.Http;
import java.util.concurrent.Semaphore;

/** Sequential: every step and every tool in turn; timeouts only checked afterwards. */
public final class SequentialAgent implements Agent {
    private static final Semaphore MODEL = new Semaphore(MODEL_CONCURRENCY);

    @Override
    public String answer(AgentWorld w, int q) throws Exception {
        long end = System.nanoTime() + DEADLINE_MS * 1_000_000;
        String[] tools = model(() -> w.plan(q)).split(",");
        StringBuilder sums = new StringBuilder();
        for (String t : tools) {
            String result = tool(w, t, q);
            sums.append(model(() -> w.summarize(result))).append(';');
        }
        String a = model(() -> w.answer(q, false));
        return System.nanoTime() > end ? "timeout" : a + "|" + sums;
    }

    private static String tool(AgentWorld w, String t, int q) throws InterruptedException {
        for (int attempt = 0; attempt < 2; attempt++) {
            long t0 = System.nanoTime();
            try {
                String r = w.tool(t, q);
                if (System.nanoTime() - t0 <= TOOL_TIMEOUT_MS * 1_000_000) {
                    return r;
                }
            } catch (java.io.IOException ignored) {
                // retry
            }
        }
        return "n/a";
    }

    interface Call {
        String run() throws Exception;
    }

    static String model(Call c) throws Exception {
        MODEL.acquire();
        try {
            while (true) {
                try {
                    return c.run();
                } catch (Http.HttpError e) {
                    if (e.status != 429) {
                        throw e;
                    }
                    Thread.sleep(20);
                }
            }
        } finally {
            MODEL.release();
        }
    }
}
