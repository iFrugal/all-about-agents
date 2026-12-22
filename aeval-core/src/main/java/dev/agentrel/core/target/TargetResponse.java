package dev.agentrel.core.target;

import java.util.List;

import dev.agentrel.core.model.ModelInfo;
import dev.agentrel.core.model.SecurityEvent;
import dev.agentrel.core.model.Span;
import dev.agentrel.core.model.ToolCall;
import dev.agentrel.core.model.Usage;
import tools.jackson.databind.JsonNode;

/** What an adapter returns for one call to the agent. The runner turns it into a trace. */
public record TargetResponse(JsonNode output, List<ToolCall> toolCalls, JsonNode endState, ModelInfo model,
                             Usage usage, List<Span> spans, List<SecurityEvent> securityEvents) {
    public static TargetResponse ofOutput(JsonNode output) {
        return new TargetResponse(output, List.of(), null, ModelInfo.UNKNOWN, Usage.ZERO, List.of(), List.of());
    }
}
