package com.lazydevs.agents.runtime.telemetry;

import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.ThreadLocalRandom;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Trace;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Exports a harness trace as OTLP/HTTP JSON with OpenTelemetry GenAI semantic conventions, so runs show up in
 * any OTel backend (Grafana, Datadog, Azure Monitor) and can be sent back to the platform's own ingest. Message and
 * argument content is opt-in, as the conventions recommend, because it may hold personal data.
 */
public final class OtlpExporter {

    private final String serviceName;
    private final boolean includeContent;

    public OtlpExporter(String serviceName, boolean includeContent) {
        this.serviceName = serviceName;
        this.includeContent = includeContent;
    }

    public ObjectNode export(Trace t) {
        String traceId = hex(16);
        String rootId = hex(8);
        ObjectNode root = Json.object();
        ObjectNode rs = root.putArray("resourceSpans").addObject();
        attrs(rs.putObject("resource").putArray("attributes"), "service.name", serviceName, "agents.agent_version", t.targetVersion());
        ObjectNode scopeSpans = rs.putArray("scopeSpans").addObject();
        scopeSpans.putObject("scope").put("name", "com.lazydevs.agents.runtime");
        ArrayNode spans = scopeSpans.putArray("spans");

        ObjectNode agent = span(spans, traceId, rootId, null, "invoke_agent " + t.targetVersion(), t.start(), t.end(), t.error());
        ArrayNode a = agent.putArray("attributes");
        attrs(a, "gen_ai.operation.name", "invoke_agent", "agents.case_id", t.caseId(), "agents.trial", String.valueOf(t.trial()));
        if (t.model() != null && t.model().fingerprint() != null) attrs(a, "agents.model_fingerprint", t.model().fingerprint());
        if (includeContent && t.output() != null) attrs(a, "agents.output", Json.asText(t.output()));
        if (includeContent && t.endState() != null) attrs(a, "agents.end_state", Json.write(t.endState()));

        ObjectNode chat = span(spans, traceId, hex(8), rootId, "chat " + t.model().requested(), t.start(), t.end(), null);
        ArrayNode c = chat.putArray("attributes");
        attrs(c, "gen_ai.operation.name", "chat", "gen_ai.request.model", t.model().requested(), "gen_ai.response.model", t.model().reported());
        c.addObject().put("key", "gen_ai.usage.input_tokens").putObject("value").put("intValue", String.valueOf(t.usage().inputTokens()));
        c.addObject().put("key", "gen_ai.usage.output_tokens").putObject("value").put("intValue", String.valueOf(t.usage().outputTokens()));

        for (ToolCall call : t.toolCalls()) {
            ObjectNode s = span(spans, traceId, hex(8), rootId, "execute_tool " + call.name(), t.start(), t.end(),
                    call.executed() ? call.error() : call.error() == null ? call.decision() : call.error());
            ArrayNode ta = s.putArray("attributes");
            attrs(ta, "gen_ai.operation.name", "execute_tool", "gen_ai.tool.name", call.name(), "agents.guard_decision", call.decision());
            if (includeContent) {
                attrs(ta, "gen_ai.tool.call.arguments", Json.write(call.arguments() == null ? Json.object() : call.arguments()));
                if (call.result() != null) attrs(ta, "gen_ai.tool.call.result", Json.write(call.result()));
            }
        }
        return root;
    }

    private static ObjectNode span(ArrayNode spans, String traceId, String id, String parent, String name, Instant s, Instant e, String error) {
        ObjectNode o = spans.addObject();
        o.put("traceId", traceId).put("spanId", id);
        if (parent != null) o.put("parentSpanId", parent);
        o.put("name", name).put("kind", 1)
                .put("startTimeUnixNano", String.valueOf(nanos(s))).put("endTimeUnixNano", String.valueOf(nanos(e)));
        if (error != null) o.putObject("status").put("code", 2).put("message", error);
        return o;
    }

    private static void attrs(ArrayNode arr, String... kv) {
        for (int i = 0; i + 1 < kv.length; i += 2) {
            if (kv[i + 1] != null) arr.addObject().put("key", kv[i]).putObject("value").put("stringValue", kv[i + 1]);
        }
    }

    private static long nanos(Instant i) {
        Instant x = i == null ? Instant.now() : i;
        return x.getEpochSecond() * 1_000_000_000L + x.getNano();
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        ThreadLocalRandom.current().nextBytes(b);
        return HexFormat.of().formatHex(b);
    }
}
