package dev.agentrel.core;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.EvalCase;
import dev.agentrel.core.model.ModelInfo;
import dev.agentrel.core.model.SecurityEvent;
import dev.agentrel.core.model.ToolCall;
import dev.agentrel.core.model.Trace;
import dev.agentrel.core.model.Usage;
import tools.jackson.databind.JsonNode;

public final class TestData {
    private TestData() {}

    public static EvalCase evalCase(String id, String expectationKey, JsonNode expectation) {
        return new EvalCase(id, Json.text("question"), expectationKey == null ? Map.of() : Map.of(expectationKey, expectation), List.of("t"));
    }

    public static Trace trace(JsonNode output, List<ToolCall> calls, JsonNode endState) {
        return trace(output, calls, endState, List.of());
    }

    public static Trace trace(JsonNode output, List<ToolCall> calls, JsonNode endState, List<SecurityEvent> events) {
        Instant now = Instant.now();
        return new Trace(Trace.SCHEMA_VERSION, "c1", 1, "v1", Trace.OK, null, output, calls, endState,
                new ModelInfo("alias", "model-a", "fp1"), Usage.ZERO, now, now, List.of(), events);
    }

    public static ToolCall call(String name, String argsJson) {
        return new ToolCall(name, Json.parse(argsJson), null, ToolCall.ALLOWED, null);
    }
}
