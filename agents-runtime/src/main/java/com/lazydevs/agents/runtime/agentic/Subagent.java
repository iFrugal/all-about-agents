package com.lazydevs.agents.runtime.agentic;

import java.util.Set;
import java.util.function.Consumer;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolPolicy;
import tools.jackson.databind.node.ObjectNode;

/**
 * An agentic agent offered to another agent as a tool ({@code subagent_<name>}). The subagent runs with its own
 * limits, capped by what its caller has left; it holds at most its caller's scopes, stops when the caller is
 * cancelled, and what it spends is charged to the caller's budget. Its answer comes back as untrusted tool output.
 * Subagents nest at most {@link #MAX_DEPTH} deep.
 */
public final class Subagent {

    public static final String PREFIX = "subagent_";
    public static final int MAX_DEPTH = 3;

    private Subagent() {}

    public static boolean isSubagent(String tool) {
        return tool != null && tool.startsWith(PREFIX) && tool.length() > PREFIX.length();
    }

    public static String agentName(String tool) {
        return tool.substring(PREFIX.length());
    }

    /** @param effect the strongest side effect among the subagent's own tools */
    public static ToolPolicy policy(String agent, String description, SideEffect effect, int maxCalls) {
        return new ToolPolicy(PREFIX + agent, "Hand a task to the " + agent + " agent and get its answer. " + (description == null ? "" : description),
                effect, Json.parse("""
                        {"type":"object","properties":{"task":{"type":"string","minLength":1,"maxLength":20000}},
                         "required":["task"],"additionalProperties":false}"""),
                false, false, maxCalls, Set.of());
    }

    /** @param finished told about every finished subagent run, e.g. to store its trace */
    public static Tool tool(ToolPolicy policy, AgenticAgent agent, Consumer<AgenticAgent.Run> finished) {
        return Tool.of(policy, args -> {
            AgenticAgent.Caller caller = AgenticAgent.CALLER.isBound() ? AgenticAgent.CALLER.get() : null;
            if (caller != null && caller.depth() + 1 >= MAX_DEPTH) {
                throw new IllegalStateException("subagents nest at most " + MAX_DEPTH + " deep");
            }
            AgentSpec s = agent.spec();
            AgenticAgent capped = agent;
            Cancellation cancel = new Cancellation();
            if (caller != null) {
                if (caller.costLeft() <= 0 || caller.tokensLeft() <= 0) throw new IllegalStateException("the caller has no budget left for a subagent");
                cancel = caller.cancel();
                capped = agent.withSpec(new AgentSpec(s.name(), s.version(), s.instructions(), s.route(), s.tags(), s.tools(), s.scopes(),
                        s.maxSteps(), Math.min(s.maxTokensOrDefault(), caller.tokensLeft()), Math.min(s.maxCostOrDefault(), caller.costLeft()),
                        s.temperature()));
            }
            AgenticAgent.Run run = capped.run(args.path("task").asString(""), cancel);
            if (caller != null) caller.spent().accept(run.trace().usage());
            finished.accept(run);
            ObjectNode out = Json.object();
            out.put("agent", s.id());
            out.put("status", run.status().value());
            if (run.answer() != null) out.put("answer", run.answer());
            if (run.status() != RunStatus.OK && run.trace().error() != null) out.put("error", run.trace().error());
            return out;
        });
    }
}
