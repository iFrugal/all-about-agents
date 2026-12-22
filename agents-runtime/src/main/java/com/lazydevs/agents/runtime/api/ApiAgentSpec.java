package com.lazydevs.agents.runtime.api;

import java.util.Set;

import com.lazydevs.agents.runtime.kb.InMemoryKbIndex;
import com.lazydevs.agents.runtime.kb.KbIndex;
import com.lazydevs.agents.runtime.router.RouteSpec;
import tools.jackson.databind.JsonNode;

/**
 * An API-mode agent: one request in, structured output out. {@code outputSchema} is the contract the output
 * must meet; a reply that fails it is sent back once per {@code maxRepairs} with the validation errors.
 * {@code callerInstructions} decides whether callers may add their own system instructions; they are placed
 * after the agent's instructions and cannot override them.
 *
 * <p>{@code structuredOutput} also sends the schema to the provider's native structured output (JSON schema
 * response format), for models that support it; the reply is still validated here. {@code reasoningEffort} is passed
 * to reasoning models. {@code promptMode} "raw" sends the instructions and the caller's prompt exactly as written,
 * with no preamble or schema text; caller data and retrieval are then not allowed, because nothing would mark them
 * as untrusted. {@code hooks} names {@link ApiAgentHook}s to run around the model call, in order.
 */
public record ApiAgentSpec(String name, String version, String instructions, JsonNode outputSchema, RouteSpec route,
                           Set<String> tags, Retrieval retrieval, Integer maxRepairs, Double temperature, Integer maxTokens,
                           Boolean callerInstructions, Boolean structuredOutput, String reasoningEffort, String promptMode,
                           java.util.List<String> hooks) {

    public static final String GUARDED = "guarded";
    public static final String RAW = "raw";

    public ApiAgentSpec(String name, String version, String instructions, JsonNode outputSchema, RouteSpec route, Set<String> tags,
                        Retrieval retrieval, Integer maxRepairs, Double temperature, Integer maxTokens, Boolean callerInstructions) {
        this(name, version, instructions, outputSchema, route, tags, retrieval, maxRepairs, temperature, maxTokens, callerInstructions,
                null, null, null, null);
    }

    public boolean raw() {
        return RAW.equals(promptMode);
    }

    /** Checks the options that do not depend on the server. */
    public void validate() {
        if (promptMode != null && !GUARDED.equals(promptMode) && !RAW.equals(promptMode)) {
            throw new IllegalArgumentException("promptMode must be guarded or raw");
        }
        if (raw() && retrieval != null) {
            throw new IllegalArgumentException("a raw-prompt agent cannot use retrieval, because the passages could not be marked as untrusted");
        }
        if (reasoningEffort != null && !com.lazydevs.agents.runtime.model.ModelRequest.EFFORTS.contains(reasoningEffort)) {
            throw new IllegalArgumentException("reasoningEffort must be one of " + new java.util.TreeSet<>(com.lazydevs.agents.runtime.model.ModelRequest.EFFORTS));
        }
        if (Boolean.TRUE.equals(structuredOutput) && outputSchema == null) {
            throw new IllegalArgumentException("structuredOutput needs an outputSchema");
        }
    }

    public record Retrieval(String knowledgeBase, Integer topK, KbIndex.Mode mode) {
        public int topKOrDefault() {
            return topK == null ? 4 : topK;
        }

        public KbIndex.Mode modeOrDefault() {
            return mode == null ? KbIndex.Mode.HYBRID : mode;
        }
    }

    public ApiAgentSpec {
        tags = tags == null ? Set.of() : Set.copyOf(tags);
        hooks = hooks == null ? java.util.List.of() : java.util.List.copyOf(hooks);
    }

    public String id() {
        return name + "@" + version;
    }

    public int maxRepairsOrDefault() {
        return maxRepairs == null ? 1 : maxRepairs;
    }
}
