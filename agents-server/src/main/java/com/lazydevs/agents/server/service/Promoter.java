package com.lazydevs.agents.server.service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.runtime.telemetry.TraceRecorder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Turns a stored (already redacted) trace into a dataset case: a production failure becomes a regression test.
 * The input is what the trace recorded the agent was asked, and a trace without one is refused; expectations are drafted from the trace (end state, and the
 * executed tool calls as an ordered subset) for a person to correct. The case is tagged "promoted" and
 * "needs-review", appended to a JSONL file inside the workspace, and the change is audited.
 */
@Service
public class Promoter {

    private final TraceStore traces;
    private final Workspace workspace;
    private final PlatformAudit audit;

    public Promoter(TraceStore traces, Workspace workspace, PlatformAudit audit) {
        this.traces = traces;
        this.workspace = workspace;
        this.audit = audit;
    }

    public ObjectNode promote(String tenant, String actor, String traceId, String datasetPath, String caseId, List<String> expect)
            throws IOException {
        Trace t = traces.findAny(tenant, traceId).orElseThrow(() -> new IllegalArgumentException("no trace " + traceId));
        Path file = workspace.resolveForWrite(datasetPath, ".jsonl");
        ObjectNode c = Json.object();
        c.put("id", caseId == null || caseId.isBlank() ? "prod-" + traceId : caseId);
        c.set("input", input(t).orElseThrow(() -> new IllegalArgumentException("trace " + traceId
                + " did not record its input, so it cannot be a test case. Agent traces stored by an older version have none: run the agent again and use the new trace.")));
        ObjectNode exp = c.putObject("expectations");
        if (expect.contains("end_state") && t.endState() != null && !t.endState().isNull()) {
            exp.set("end_state", t.endState());
        }
        if (expect.contains("tool_calls")) {
            ArrayNode calls = Json.array();
            for (ToolCall call : t.toolCalls()) {
                if (call.executed()) {
                    calls.addObject().put("name", call.name()).set("args", call.arguments());
                }
            }
            if (!calls.isEmpty()) {
                exp.putObject("tool_calls").put("mode", "ordered").set("calls", calls);
            }
        }
        if (expect.contains("output")) {
            exp.set("exact", t.output());
        }
        c.putArray("tags").add("promoted").add("needs-review");
        String line = Json.write(c) + "\n";
        if (line.length() > 1_000_000) {
            throw new IllegalArgumentException("trace is too large to promote");
        }
        Files.writeString(file, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        audit.record(tenant, actor, "dataset.promote", workspace.root().relativize(file).toString(),
                Json.object().put("trace", traceId).put("case", c.path("id").asString()));
        return c;
    }

    /**
     * What the agent was asked. A trace recorded here has it on its root span or not at all: the inputs of later spans
     * are the steps' own. An imported trace may have it on any span, so there the first one is used.
     */
    static Optional<JsonNode> input(Trace t) {
        boolean ours = !t.spans().isEmpty() && TraceRecorder.ROOT.equals(t.spans().get(0).id());
        return t.spans().stream().limit(ours ? 1 : Long.MAX_VALUE).map(Span::input).filter(Promoter::says).findFirst();
    }

    private static boolean says(JsonNode in) {
        return in != null && !in.isNull() && !(in.isString() && in.stringValue().isBlank()) && !(in.isContainer() && in.isEmpty());
    }
}
