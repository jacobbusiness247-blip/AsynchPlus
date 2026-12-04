package io.asyncplus.fair.agents;

/**
 * Requirement for answering question {@code q}:
 * <ol>
 *   <li>Ask the planner model which tools to use.</li>
 *   <li>Call those tools in parallel. Each call has a 300 ms timeout and one retry; a tool
 *       that still fails contributes "n/a".</li>
 *   <li>Summarise every tool result with the summariser model, in parallel.</li>
 *   <li>Ask the answer model; if it has not answered in 400 ms, also ask the backup
 *       endpoint; take the first answer and cancel the other.</li>
 *   <li>At most {@code MODEL_CONCURRENCY} model calls may be in flight across all agents
 *       in the process (the provider's limit); a 429 is retried after 20 ms.</li>
 *   <li>If the whole answer is not ready within 3 s, return "timeout" and leave no call running.</li>
 * </ol>
 */
public interface Agent {
    int MODEL_CONCURRENCY = 48;
    long TOOL_TIMEOUT_MS = 300;
    long HEDGE_MS = 400;
    long DEADLINE_MS = 3_000;

    String answer(AgentWorld w, int q) throws Exception;

}
