package com.lazydevs.agents.runtime.model;

import java.util.List;

import tools.jackson.databind.JsonNode;

/** A provider-neutral model call. {@code outputSchema}, when set, asks for JSON matching it. */
public record ModelRequest(List<ChatMessage> messages, List<ToolSpec> tools, JsonNode outputSchema, Double temperature,
                           Integer maxTokens) {
    public ModelRequest {
        messages = List.copyOf(messages);
        tools = tools == null ? List.of() : List.copyOf(tools);
    }

    public int inputChars() {
        return messages.stream().mapToInt(m -> m.content() == null ? 0 : m.content().length()).sum();
    }
}
