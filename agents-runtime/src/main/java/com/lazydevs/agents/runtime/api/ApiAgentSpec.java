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
 *
 * <p>{@code structuredOutput} also sends the schema to the provider's native structured output (JSON schema
 * response format), for models that support it; the reply is still validated here. {@code reasoningEffort} is passed
 * to reasoning models. {@code promptMode} "raw" sends the instructions and the caller's prompt exactly as written,
 * with no preamble or schema text; caller data and retrieval are then not allowed, because nothing would mark them
 * as untrusted. {@code hooks} names {@link ApiAgentHook}s to run around the model call, in order. {@code replySchema}
 * is what the model must reply with when hooks reshape it into {@code outputSchema} (asked for, repaired against and
 * sent as native structured output); {@code maxHookCalls} caps the extra model calls hooks make per request (default 2;
 * the server sets the ceiling).
 *
 * <p>{@code jsonMode} asks the provider for any valid JSON (OpenAI and Azure OpenAI {@code json_object}), which stops
 * replies that are cut short or wrapped in prose. Left unset, it is on for guarded agents with a schema that do not use
 * {@code structuredOutput}. Providers without such a mode rely on the prompt and the repair loop.
 */
public record ApiAgentSpec(String name, String version, String instructions, JsonNode outputSchema, RouteSpec route,
                           Set<String> tags, Retrieval retrieval, Integer maxRepairs, Double temperature, Integer maxTokens,
                           Boolean callerInstructions, Boolean structuredOutput, String reasoningEffort, String promptMode,
                           java.util.List<String> hooks, JsonNode replySchema, Integer maxHookCalls, Boolean jsonMode) {

    public static final String GUARDED = "guarded";
    public static final String RAW = "raw";

    public ApiAgentSpec(String name, String version, String instructions, JsonNode outputSchema, RouteSpec route, Set<String> tags,
                        Retrieval retrieval, Integer maxRepairs, Double temperature, Integer maxTokens, Boolean callerInstructions) {
        this(name, version, instructions, outputSchema, route, tags, retrieval, maxRepairs, temperature, maxTokens, callerInstructions,
                null, null, null, null, null, null, null);
    }

    public ApiAgentSpec(String name, String version, String instructions, JsonNode outputSchema, RouteSpec route, Set<String> tags,
                        Retrieval retrieval, Integer maxRepairs, Double temperature, Integer maxTokens, Boolean callerInstructions,
                        Boolean structuredOutput, String reasoningEffort, String promptMode, java.util.List<String> hooks,
                        JsonNode replySchema, Integer maxHookCalls) {
        this(name, version, instructions, outputSchema, route, tags, retrieval, maxRepairs, temperature, maxTokens, callerInstructions,
                structuredOutput, reasoningEffort, promptMode, hooks, replySchema, maxHookCalls, null);
    }

    /** Whether calls ask the provider for plain JSON: as set, else when there is a schema, no native structured output, and guarded prompts. */
    public boolean jsonModeOn() {
        if (Boolean.TRUE.equals(structuredOutput) || modelSchema() == null && !Boolean.TRUE.equals(jsonMode)) return false;
        return jsonMode != null ? jsonMode : !raw();
    }

    /** The schema the model's reply must meet: {@code replySchema} when hooks reshape the output, else the output schema. */
    public JsonNode modelSchema() {
        return replySchema != null ? replySchema : outputSchema;
    }

    public int maxHookCallsOrDefault() {
        return maxHookCalls == null ? 2 : maxHookCalls;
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
        if (replySchema != null && (hooks == null || hooks.isEmpty())) {
            throw new IllegalArgumentException("replySchema is for agents whose hooks reshape the reply; without hooks, use outputSchema");
        }
        if (maxHookCalls != null && maxHookCalls < 0) {
            throw new IllegalArgumentException("maxHookCalls cannot be negative");
        }
        if (Boolean.TRUE.equals(jsonMode) && Boolean.TRUE.equals(structuredOutput)) {
            throw new IllegalArgumentException("choose jsonMode or structuredOutput, not both: structuredOutput already returns JSON");
        }
        if (Boolean.TRUE.equals(jsonMode) && raw() && (instructions == null || !instructions.toLowerCase(java.util.Locale.ROOT).contains("json"))) {
            throw new IllegalArgumentException("jsonMode on a raw-prompt agent needs the word JSON in its instructions; providers refuse JSON mode without it");
        }
        if (Boolean.TRUE.equals(structuredOutput) && modelSchema() == null) {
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
        outputSchema = Json.orNull(outputSchema);
        tags = tags == null ? Set.of() : Set.copyOf(tags);
        hooks = hooks == null ? java.util.List.of() : java.util.List.copyOf(hooks);
        replySchema = Json.orNull(replySchema);
    }

    public String id() {
        return name + "@" + version;
    }

    public int maxRepairsOrDefault() {
        return maxRepairs == null ? 1 : maxRepairs;
    }
}
