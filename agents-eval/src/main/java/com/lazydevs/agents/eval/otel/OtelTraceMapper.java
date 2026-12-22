package com.lazydevs.agents.eval.otel;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.Usage;
import tools.jackson.databind.JsonNode;

/**
 * Maps OTLP/HTTP JSON (OpenTelemetry GenAI semantic conventions) into the platform's own versioned trace
 * schema. The GenAI conventions are still at Development status, so the mapping is isolated here and the
 * raw payload is kept beside every mapped trace.
 *
 * <p>Read: {@code gen_ai.operation.name} (chat, execute_tool, invoke_agent), {@code gen_ai.tool.name},
 * {@code gen_ai.tool.call.arguments}, {@code gen_ai.tool.call.result}, {@code gen_ai.request.model},
 * {@code gen_ai.response.model}, {@code gen_ai.usage.input_tokens}, {@code gen_ai.usage.output_tokens},
 * {@code gen_ai.output.messages}. Platform attributes: {@code agents.case_id}, {@code agents.trial},
 * {@code agents.agent_version}, {@code agents.output}, {@code agents.end_state}, {@code agents.model_fingerprint}.
 */
public final class OtelTraceMapper {

    public record Mapped(String traceId, Trace trace, JsonNode raw) {}

    private record RawSpan(String traceId, String spanId, String parentId, String name, long start, long end,
                           boolean error, String errorMessage, Map<String, JsonNode> attrs) {}

    public List<Mapped> map(JsonNode otlp) {
        Map<String, List<RawSpan>> byTrace = new LinkedHashMap<>();
        for (JsonNode rs : otlp.path("resourceSpans")) {
            Map<String, JsonNode> resourceAttrs = attrs(rs.path("resource").path("attributes"));
            for (JsonNode ss : rs.path("scopeSpans")) {
                for (JsonNode s : ss.path("spans")) {
                    Map<String, JsonNode> a = new HashMap<>(resourceAttrs);
                    a.putAll(attrs(s.path("attributes")));
                    boolean error = s.path("status").path("code").asInt(0) == 2
                            || "STATUS_CODE_ERROR".equals(s.path("status").path("code").asString(""));
                    RawSpan r = new RawSpan(s.path("traceId").asString(""), s.path("spanId").asString(""),
                            s.path("parentSpanId").asString(""), s.path("name").asString(""),
                            s.path("startTimeUnixNano").asLong(0), s.path("endTimeUnixNano").asLong(0), error,
                            s.path("status").path("message").asString(null), a);
                    byTrace.computeIfAbsent(r.traceId(), k -> new ArrayList<>()).add(r);
                }
            }
        }
        List<Mapped> out = new ArrayList<>();
        byTrace.forEach((id, spans) -> out.add(new Mapped(id, toTrace(id, spans), otlp)));
        return out;
    }

    private Trace toTrace(String traceId, List<RawSpan> spans) {
        spans.sort(Comparator.comparingLong(RawSpan::start));
        String caseId = first(spans, "agents.case_id", traceId);
        int trial = Integer.parseInt(first(spans, "agents.trial", "1"));
        String version = first(spans, "agents.agent_version", "unversioned");
        List<ToolCall> calls = new ArrayList<>();
        List<Span> out = new ArrayList<>();
        String requested = null, reported = null, fingerprint = first(spans, "agents.model_fingerprint", null);
        long in = 0, outTok = 0;
        String output = null;
        JsonNode endState = null;
        boolean anyError = false;
        String errorMsg = null;
        long minStart = Long.MAX_VALUE, maxEnd = 0;
        for (RawSpan s : spans) {
            minStart = Math.min(minStart, s.start());
            maxEnd = Math.max(maxEnd, s.end());
            String op = text(s.attrs(), "gen_ai.operation.name");
            String type = switch (op == null ? "" : op) {
                case "chat", "text_completion", "generate_content" -> Span.MODEL;
                case "execute_tool" -> Span.TOOL;
                case "invoke_agent", "create_agent" -> Span.AGENT;
                case "embeddings", "retrieval" -> Span.RETRIEVAL;
                default -> Span.CUSTOM;
            };
            if (Span.TOOL.equals(type)) {
                JsonNode args = Json.parseLenient(text(s.attrs(), "gen_ai.tool.call.arguments"));
                JsonNode result = s.attrs().containsKey("gen_ai.tool.call.result")
                        ? Json.parseLenient(text(s.attrs(), "gen_ai.tool.call.result")) : null;
                String decision = text(s.attrs(), "agents.guard_decision");
                calls.add(new ToolCall(String.valueOf(text(s.attrs(), "gen_ai.tool.name")), args, result,
                        decision == null ? ToolCall.ALLOWED : decision, s.error() ? s.errorMessage() : null));
            }
            if (Span.MODEL.equals(type)) {
                requested = coalesce(text(s.attrs(), "gen_ai.request.model"), requested);
                reported = coalesce(text(s.attrs(), "gen_ai.response.model"), reported);
                fingerprint = coalesce(text(s.attrs(), "gen_ai.openai.response.system_fingerprint"), fingerprint);
                in += num(s.attrs(), "gen_ai.usage.input_tokens");
                outTok += num(s.attrs(), "gen_ai.usage.output_tokens");
                String msgs = text(s.attrs(), "gen_ai.output.messages");
                if (msgs != null) {
                    output = lastText(Json.parseLenient(msgs), output);
                }
            }
            if (s.attrs().containsKey("agents.output")) {
                output = text(s.attrs(), "agents.output");
            }
            if (s.attrs().containsKey("agents.end_state")) {
                endState = Json.parseLenient(text(s.attrs(), "agents.end_state"));
            }
            if (s.error() && (s.parentId() == null || s.parentId().isEmpty())) {
                anyError = true;
                errorMsg = s.errorMessage();
            }
            var attrNode = Json.object();
            s.attrs().forEach(attrNode::set);
            out.add(new Span(s.spanId(), s.parentId().isEmpty() ? null : s.parentId(), type, s.name(), attrNode, null,
                    nanos(s.start()), nanos(s.end()), null, null, s.error() ? s.errorMessage() : null));
        }
        return new Trace(Trace.SCHEMA_VERSION, caseId, trial, version, anyError ? Trace.ERROR : Trace.OK, errorMsg,
                output == null ? null : Json.text(output), calls, endState, new ModelInfo(requested, reported, fingerprint),
                in + outTok > 0 ? Usage.unpriced(in, outTok) : Usage.ZERO, nanos(minStart == Long.MAX_VALUE ? 0 : minStart), nanos(maxEnd), out, List.of());
    }

    private static String lastText(JsonNode msgs, String fallback) {
        String last = fallback;
        if (msgs.isArray()) {
            for (JsonNode m : msgs) {
                for (JsonNode part : m.path("parts")) {
                    if (part.has("content")) {
                        last = part.get("content").asString();
                    }
                }
                if (m.has("content") && m.get("content").isString()) {
                    last = m.get("content").asString();
                }
            }
        } else if (msgs.isString()) {
            last = msgs.stringValue();
        }
        return last;
    }

    private static Map<String, JsonNode> attrs(JsonNode list) {
        Map<String, JsonNode> m = new HashMap<>();
        for (JsonNode kv : list) {
            JsonNode v = kv.path("value");
            JsonNode val;
            if (v.has("stringValue")) val = v.get("stringValue");
            else if (v.has("intValue")) val = Json.tree(v.get("intValue").asLong());
            else if (v.has("doubleValue")) val = v.get("doubleValue");
            else if (v.has("boolValue")) val = v.get("boolValue");
            else val = v;
            m.put(kv.path("key").asString(), val);
        }
        return m;
    }

    private static String first(List<RawSpan> spans, String key, String def) {
        for (RawSpan s : spans) {
            if (s.attrs().containsKey(key)) {
                return s.attrs().get(key).asString();
            }
        }
        return def;
    }

    private static String text(Map<String, JsonNode> a, String key) {
        JsonNode n = a.get(key);
        return n == null || n.isNull() ? null : n.asString();
    }

    private static long num(Map<String, JsonNode> a, String key) {
        JsonNode n = a.get(key);
        if (n == null) return 0;
        return n.isNumber() ? n.asLong() : Long.parseLong(n.asString("0"));
    }

    private static String coalesce(String a, String b) {
        return a != null ? a : b;
    }

    private static Instant nanos(long n) {
        return Instant.ofEpochSecond(n / 1_000_000_000L, n % 1_000_000_000L);
    }
}
