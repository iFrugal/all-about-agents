package com.lazydevs.agents.eval.target;

import java.util.List;

import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.SecurityEvent;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Usage;
import tools.jackson.databind.JsonNode;

/** What an adapter returns for one call to the agent. The runner turns it into a trace. */
public record TargetResponse(JsonNode output, List<ToolCall> toolCalls, JsonNode endState, ModelInfo model,
                             Usage usage, List<Span> spans, List<SecurityEvent> securityEvents) {
    public static TargetResponse ofOutput(JsonNode output) {
        return new TargetResponse(output, List.of(), null, ModelInfo.UNKNOWN, Usage.ZERO, List.of(), List.of());
    }
}
