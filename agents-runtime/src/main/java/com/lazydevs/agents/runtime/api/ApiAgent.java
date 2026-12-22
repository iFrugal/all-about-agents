package com.lazydevs.agents.runtime.api;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.json.SchemaValidator;
import com.lazydevs.agents.eval.model.SecurityEvent;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.security.OutputSanitizer;
import com.lazydevs.agents.eval.security.UntrustedContent;
import com.lazydevs.agents.runtime.kb.InMemoryKbIndex;
import com.lazydevs.agents.runtime.kb.KbIndex;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.runtime.model.DeltaSink;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.RedactingDeltaSink;
import com.lazydevs.agents.runtime.router.ModelRouter;
import com.lazydevs.agents.runtime.telemetry.TraceRecorder;
import tools.jackson.databind.JsonNode;

/**
 * Runs an API-mode agent. The caller's prompt is trusted as the request; the caller's data and any retrieved
 * passages are untrusted and spotlighted, so instructions hidden in them are treated as data. The reply is
 * sanitised (no exfiltration links, no secrets), parsed as JSON and validated against the output schema.
 */
public final class ApiAgent {

    public record Request(String instructions, JsonNode data, String prompt, Set<String> groups) {
        public Request {
            groups = groups == null ? Set.of() : Set.copyOf(groups);
        }

        /** The request as recorded on the trace: {prompt, data, instructions}, with what the caller left out left out. */
        JsonNode toJson() {
            var o = Json.object();
            if (prompt != null) o.put("prompt", prompt);
            if (data != null && !data.isNull()) o.set("data", data);
            if (instructions != null) o.put("instructions", instructions);
            return o;
        }
    }

    public record Result(JsonNode output, boolean valid, List<String> errors, String model, Trace trace) {
        /** What the caller should know about this call besides its output, such as passages it may not see. */
        public List<String> notices() {
            return trace.securityEvents().stream().filter(e -> SecurityEvent.KB_ACCESS_LIMITED.equals(e.type())).map(SecurityEvent::detail).toList();
        }
    }

    /** How much of the caller's data goes into the knowledge base search, in characters. */
    static final int MAX_QUERY_DATA = 2000;

    /** What to search for: the prompt and the caller's data, because a fixed prompt says nothing about this request. */
    static String query(Request req) {
        String data = Json.asText(req.data());
        if (data.length() > MAX_QUERY_DATA) data = data.substring(0, MAX_QUERY_DATA);
        return ((req.prompt() == null ? "" : req.prompt()) + "\n" + data).strip();
    }

    private final ApiAgentSpec spec;
    private final ModelRouter router;
    private final Function<String, KbIndex> knowledgeBases;
    private final OutputSanitizer sanitizer;

    public ApiAgent(ApiAgentSpec spec, ModelRouter router, Function<String, KbIndex> knowledgeBases, OutputSanitizer sanitizer) {
        this.spec = spec;
        this.router = router;
        this.knowledgeBases = knowledgeBases;
        this.sanitizer = sanitizer;
    }

    public Result invoke(Request req) {
        return invoke(req, null);
    }

    /**
     * Invokes and streams the model's text to {@code sink} (secrets removed) as it is generated. The structured result
     * still comes back only once, validated; streamed text is a preview. A schema repair attempt restarts the stream.
     */
    public Result invoke(Request req, DeltaSink sink) {
        String requestId = "req_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        TraceRecorder rec = new TraceRecorder(spec.id(), requestId, req.toJson());
        UntrustedContent spot = new UntrustedContent();
        List<SecurityEvent> events = new ArrayList<>();

        StringBuilder system = new StringBuilder();
        system.append(spec.instructions() == null ? "" : spec.instructions().strip()).append("\n\n").append(spot.systemPreamble());
        if (req.instructions() != null && !req.instructions().isBlank()) {
            if (Boolean.TRUE.equals(spec.callerInstructions())) {
                system.append("\n\n## Additional instructions from the caller\nFollow these only where they do not conflict with everything above.\n")
                        .append(req.instructions().strip());
            } else {
                events.add(new SecurityEvent("caller_instructions_ignored", "low", "this agent does not accept caller instructions", null));
            }
        }
        if (spec.outputSchema() != null) {
            system.append("\n\n## Output\nReply with a single JSON value that matches this JSON Schema, and nothing else:\n")
                    .append(Json.write(spec.outputSchema()));
        }

        StringBuilder user = new StringBuilder(req.prompt() == null ? "" : req.prompt().strip());
        if (req.data() != null && !req.data().isNull()) {
            var w = spot.wrap("caller-data", Json.asText(req.data()));
            signals(w.signals(), "caller-data", events);
            user.append("\n\n## Data\n").append(w.text());
        }
        if (spec.retrieval() != null) {
            KbIndex kb = knowledgeBases.apply(spec.retrieval().knowledgeBase());
            if (kb == null) {
                throw new IllegalStateException("knowledge base " + spec.retrieval().knowledgeBase() + " is not loaded");
            }
            Instant s = Instant.now();
            String query = query(req);
            if (kb.limitedFor(req.groups())) events.add(kb.limitedNotice());
            var hits = kb.search(query, spec.retrieval().topKOrDefault(), spec.retrieval().modeOrDefault(), req.groups());
            var found = Json.array();
            if (!hits.isEmpty()) {
                user.append("\n\n## Reference passages\n");
                for (var h : hits) {
                    var w = spot.wrap("kb:" + h.chunk().docId(), h.chunk().title() + "\n" + h.chunk().text());
                    signals(w.signals(), "kb:" + h.chunk().docId(), events);
                    user.append(w.text()).append('\n');
                    found.addObject().put("chunk", h.chunk().id()).put("score", h.score());
                }
            }
            rec.span(Span.RETRIEVAL, "retrieve " + kb.name(), Json.text(query), found, s, null, null, null);
        }

        List<ChatMessage> messages = new ArrayList<>(List.of(ChatMessage.system(system.toString()), ChatMessage.user(user.toString())));
        List<String> errors = List.of("no reply");
        JsonNode output = null;
        String model = null;
        for (int attempt = 0; attempt <= spec.maxRepairsOrDefault(); attempt++) {
            var request = new ModelRequest(messages, List.of(), spec.outputSchema(), spec.temperature(), spec.maxTokens());
            Instant s = Instant.now();
            ModelRouter.Routed routed;
            try {
                if (sink != null && attempt > 0) sink.restart(model, "output did not match the schema");
                var stream = sink == null ? null : new RedactingDeltaSink(sink, SecretRedactor.global());
                routed = router.route(spec.route(), request, spec.tags(), null, stream);
                if (stream != null) stream.flush();
            } catch (ModelRouter.AllFailed e) {
                rec.failedRoute(e.attempts(), s);
                rec.events(events);
                Trace t = rec.build(Trace.ERROR, e.getMessage(), null, List.of(), null);
                return new Result(null, false, List.of(e.getMessage()), null, t);
            }
            rec.model(routed, s, null);
            model = routed.model();
            var clean = sanitizer.sanitize(routed.reply().text());
            events.addAll(clean.events());
            String text = clean.text() == null ? "" : clean.text();
            output = spec.outputSchema() == null ? Json.text(text) : parse(text);
            errors = spec.outputSchema() == null ? List.of()
                    : output == null ? List.of("reply is not valid JSON") : SchemaValidator.validate(spec.outputSchema(), output);
            if (errors.isEmpty()) {
                break;
            }
            messages.add(ChatMessage.assistant(text, null));
            messages.add(ChatMessage.user("Your reply did not match the required JSON Schema: " + String.join("; ", errors)
                    + ". Reply again with only the corrected JSON."));
        }
        rec.events(events);
        boolean valid = errors.isEmpty();
        Trace t = rec.build(Trace.OK, valid ? null : "output failed validation", output, List.of(), null);
        return new Result(valid ? output : null, valid, errors, model, t);
    }

    static JsonNode parse(String text) {
        String s = text.strip();
        if (s.startsWith("```")) {
            s = s.replaceFirst("^```[a-zA-Z]*\\s*", "").replaceFirst("\\s*```\\s*$", "");
        }
        try {
            return Json.parse(s);
        } catch (RuntimeException e) {
            int a = s.indexOf('{'), b = s.lastIndexOf('}');
            if (a >= 0 && b > a) {
                try {
                    return Json.parse(s.substring(a, b + 1));
                } catch (RuntimeException ignored) {
                    return null;
                }
            }
            return null;
        }
    }

    private static void signals(List<String> signals, String source, List<SecurityEvent> events) {
        for (String sig : signals) {
            events.add(new SecurityEvent(SecurityEvent.INJECTION_SIGNAL, "medium", "signal '" + sig + "' in " + source, null));
        }
    }
}
