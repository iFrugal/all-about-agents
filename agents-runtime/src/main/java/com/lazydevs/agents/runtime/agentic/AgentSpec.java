package com.lazydevs.agents.runtime.agentic;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import com.lazydevs.agents.runtime.router.RouteSpec;

/**
 * A fully agentic agent: it plans the task and decides its own model and tool calls, inside hard limits.
 * {@code tools} must each have a policy in the tool guard; {@code scopes} are the permissions this agent holds.
 * Budgets are enforced by the runtime, not by asking the model: steps, tool calls, tokens and cost.
 */
public record AgentSpec(String name, String version, String instructions, RouteSpec route, Set<String> tags, List<String> tools,
                        Set<String> scopes, Integer maxSteps, Long maxTokens, Double maxCostUsd, Double temperature) {
    public AgentSpec {
        tags = tags == null ? Set.of() : Set.copyOf(tags);
        tools = tools == null ? List.of() : List.copyOf(tools);
        scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
    }

    /** This agent with one more tool, unless it lists it already. */
    public AgentSpec withTool(String tool) {
        if (tools.contains(tool)) return this;
        var more = new ArrayList<>(tools);
        more.add(tool);
        return new AgentSpec(name, version, instructions, route, tags, more, scopes, maxSteps, maxTokens, maxCostUsd, temperature);
    }

    public String id() {
        return name + "@" + version;
    }

    public int maxStepsOrDefault() {
        return maxSteps == null ? 12 : maxSteps;
    }

    public long maxTokensOrDefault() {
        return maxTokens == null ? 200_000 : maxTokens;
    }

    public double maxCostOrDefault() {
        return maxCostUsd == null ? 2.0 : maxCostUsd;
    }
}
