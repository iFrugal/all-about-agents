package com.lazydevs.agents.runtime.api;

import java.util.Set;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.runtime.kb.KbIndex;
import com.lazydevs.agents.runtime.router.RouteSpec;
import tools.jackson.databind.JsonNode;

/**
 * An API-mode agent: one request in, structured output out. {@code outputSchema} is the contract the output
 * must meet; a reply that fails it is sent back once per {@code maxRepairs} with the validation errors. Without a
 * schema (absent or null) any text is accepted and returned as a JSON string.
 * {@code callerInstructions} decides whether callers may add their own system instructions; they are placed
 * after the agent's instructions and cannot override them.
 */
public record ApiAgentSpec(String name, String version, String instructions, JsonNode outputSchema, RouteSpec route,
                           Set<String> tags, Retrieval retrieval, Integer maxRepairs, Double temperature, Integer maxTokens,
                           Boolean callerInstructions) {

    public record Retrieval(String knowledgeBase, Integer topK, KbIndex.Mode mode) {
        public int topKOrDefault() {
            return topK == null ? 4 : topK;
        }

        public KbIndex.Mode modeOrDefault() {
            return mode == null ? KbIndex.Mode.HYBRID : mode;
        }
    }

    public ApiAgentSpec {
        outputSchema = Json.orNull(outputSchema);
        tags = tags == null ? Set.of() : Set.copyOf(tags);
    }

    public String id() {
        return name + "@" + version;
    }

    public int maxRepairsOrDefault() {
        return maxRepairs == null ? 1 : maxRepairs;
    }
}
