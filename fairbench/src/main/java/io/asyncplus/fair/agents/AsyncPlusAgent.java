package io.asyncplus.fair.agents;

import static io.asyncplus.Async.*;

import io.asyncplus.Async;
import io.asyncplus.Expr;
import io.asyncplus.Limiter;
import io.asyncplus.ThrowingSupplier;
import io.asyncplus.fair.common.Http;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;

/** AsyncPlus: the agent is one expression; the deadline cancels the whole tree. */
public final class AsyncPlusAgent implements Agent {
    private static final Limiter MODEL = new Limiter(MODEL_CONCURRENCY);

    @Override
    public String answer(AgentWorld w, int q) {
        Expr<String> agent = model(() -> w.plan(q)).then(plan -> {
            List<String> tools = Arrays.asList(plan.split(","));
            Expr<List<String>> sums = forEach(tools, t -> tool(w, t, q).then(r -> model(() -> w.summarize(r))));
            Expr<String> answer = hedge(Duration.ofMillis(HEDGE_MS),
                    List.of(model(() -> w.answer(q, false)), model(() -> w.answer(q, true))));
            return seq(sums, answer).map(p -> p.second() + "|" + String.join(";", p.first()) + ";");
        });
        return agent.timeout(Duration.ofMillis(DEADLINE_MS), "timeout").run();
    }

    private static Expr<String> tool(AgentWorld w, String t, int q) {
        return call(() -> w.tool(t, q)).timeout(Duration.ofMillis(TOOL_TIMEOUT_MS)).retry(2).recover(e -> "n/a");
    }

    /** A model call under the provider's concurrency limit, retrying 429s after 20 ms (permit held, as in the baselines). */
    private static Expr<String> model(ThrowingSupplier<String> c) {
        return limit(MODEL, retry429(call(c)));
    }

    private static Expr<String> retry429(Expr<String> once) {
        return tryCatch(once, e -> e instanceof Http.HttpError h && h.status == 429
                ? Async.<String>sleep(Duration.ofMillis(20)).andThen(defer(() -> retry429(once)))
                : fail(e));
    }
}
