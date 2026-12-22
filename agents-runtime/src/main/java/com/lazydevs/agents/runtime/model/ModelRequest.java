package com.lazydevs.agents.runtime.model;

import java.util.List;

import tools.jackson.databind.JsonNode;

/**
 * A provider-neutral model call. {@code outputSchema}, when set, asks the provider for JSON matching it through its
 * native structured output. {@code reasoningEffort} (none, minimal, low, medium, high, xhigh, max) is passed to
 * models that take one; null leaves the provider's default. {@code jsonMode}, when there is no {@code outputSchema}, asks
 * for any valid JSON where the provider has such a mode (OpenAI {@code json_object}) and is ignored elsewhere.
 */
public record ModelRequest(List<ChatMessage> messages, List<ToolSpec> tools, JsonNode outputSchema, Double temperature,
                           Integer maxTokens, String reasoningEffort, boolean jsonMode) {
    public static final java.util.Set<String> EFFORTS = java.util.Set.of("none", "minimal", "low", "medium", "high", "xhigh", "max");

    public ModelRequest {
        messages = List.copyOf(messages);
        tools = tools == null ? List.of() : List.copyOf(tools);
        if (reasoningEffort != null && !EFFORTS.contains(reasoningEffort)) {
            throw new IllegalArgumentException("reasoningEffort must be one of " + new java.util.TreeSet<>(EFFORTS));
        }
    }

    public ModelRequest(List<ChatMessage> messages, List<ToolSpec> tools, JsonNode outputSchema, Double temperature, Integer maxTokens) {
        this(messages, tools, outputSchema, temperature, maxTokens, null, false);
    }

    public ModelRequest(List<ChatMessage> messages, List<ToolSpec> tools, JsonNode outputSchema, Double temperature, Integer maxTokens,
                        String reasoningEffort) {
        this(messages, tools, outputSchema, temperature, maxTokens, reasoningEffort, false);
    }

    public int inputChars() {
        return messages.stream().mapToInt(m -> m.content() == null ? 0 : m.content().length()).sum();
    }
}
