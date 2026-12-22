package com.lazydevs.agents.runtime.model;

import java.util.List;

import com.lazydevs.agents.eval.model.Usage;

/** What a model returned: text and/or tool calls, usage, and the model the provider says served it. */
public record ModelReply(String text, List<RequestedCall> toolCalls, Usage usage, String reportedModel, String fingerprint) {
    public ModelReply {
        toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        usage = usage == null ? Usage.ZERO : usage;
    }

    public static ModelReply text(String text) {
        return new ModelReply(text, List.of(), Usage.ZERO, null, null);
    }
}
