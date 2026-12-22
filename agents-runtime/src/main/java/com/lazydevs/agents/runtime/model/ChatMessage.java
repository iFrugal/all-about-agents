package com.lazydevs.agents.runtime.model;

import java.util.List;

/** One message in a model conversation. Assistant messages may carry tool calls; tool messages answer one. */
public record ChatMessage(String role, String content, List<RequestedCall> toolCalls, String toolCallId) {
    public static final String SYSTEM = "system";
    public static final String USER = "user";
    public static final String ASSISTANT = "assistant";
    public static final String TOOL = "tool";

    public ChatMessage {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
    }

    public static ChatMessage system(String text) { return new ChatMessage(SYSTEM, text, null, null); }
    public static ChatMessage user(String text) { return new ChatMessage(USER, text, null, null); }
    public static ChatMessage assistant(String text, List<RequestedCall> calls) { return new ChatMessage(ASSISTANT, text, calls, null); }
    public static ChatMessage tool(String callId, String text) { return new ChatMessage(TOOL, text, null, callId); }
}
