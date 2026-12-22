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

    /**
     * {@code messages} are earlier turns of a conversation, oldest first, sent before the prompt. Only "user" and
     * "assistant" turns are allowed, at most {@value #MAX_TURNS}; they are the caller's own words, like the prompt.
     */
    public record Request(String instructions, JsonNode data, String prompt, Set<String> groups, List<Turn> messages) {
        public Request {
            groups = groups == null ? Set.of() : Set.copyOf(groups);
            messages = messages == null ? List.of() : List.copyOf(messages);
        }

        public Request(String instructions, JsonNode data, String prompt, Set<String> groups) {
            this(instructions, data, prompt, groups, null);
        }
    }

    public record Turn(String role, String content) {}

    public static final int MAX_TURNS = 100;

    /**
     * Why a call has no valid output. {@code INVALID_OUTPUT}: the model answered but the answer failed the schema.
     * The others: no model answered. {@code RATE_LIMITED} when every model refused for rate limits,
     * {@code UNAVAILABLE} when at least one was down, timed out or had its circuit open, {@code REJECTED} when the
     * providers refused the request itself (authentication, bad request, content filter).
     */
    public enum Failure {
        INVALID_OUTPUT, RATE_LIMITED, UNAVAILABLE, REJECTED, HOOK_REJECTED;

        public String value() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        public static Failure of(List<ModelRouter.Attempt> attempts) {
            if (!attempts.isEmpty() && attempts.stream().allMatch(a -> "rate_limited".equals(a.outcome()))) return RATE_LIMITED;
            boolean down = attempts.stream().map(ModelRouter.Attempt::outcome)
                    .anyMatch(o -> Set.of("timeout", "unavailable", "circuit_open", "error", "rate_limited").contains(o));
            return down || attempts.isEmpty() ? UNAVAILABLE : REJECTED;
        }
    }

    /** {@code failure} is null when {@code valid}. */
    public record Result(JsonNode output, boolean valid, List<String> errors, String model, Trace trace, Failure failure) {
        public Result(JsonNode output, boolean valid, List<String> errors, String model, Trace trace) {
            this(output, valid, errors, model, trace, valid ? null : Failure.INVALID_OUTPUT);
        }
    }

    private final ApiAgentSpec spec;
    private final ModelRouter router;
    private final Function<String, KbIndex> knowledgeBases;
    private final OutputSanitizer sanitizer;
    private final String tenant;
    private final List<ApiAgentHook> hooks;

    public ApiAgent(ApiAgentSpec spec, ModelRouter router, Function<String, KbIndex> knowledgeBases, OutputSanitizer sanitizer) {
        this(spec, router, knowledgeBases, sanitizer, null, List.of());
    }

    /** @param hooks the hooks this agent names, in its order */
    public ApiAgent(ApiAgentSpec spec, ModelRouter router, Function<String, KbIndex> knowledgeBases, OutputSanitizer sanitizer,
                    String tenant, List<ApiAgentHook> hooks) {
        this.spec = spec;
        this.router = router;
        this.knowledgeBases = knowledgeBases;
        this.sanitizer = sanitizer;
        this.tenant = tenant;
        this.hooks = List.copyOf(hooks);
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
        TraceRecorder rec = new TraceRecorder(spec.id(), requestId);
        UntrustedContent spot = new UntrustedContent();
        List<SecurityEvent> events = new ArrayList<>();

        for (Turn t : req.messages()) {
            if (t == null || !(ChatMessage.USER.equals(t.role()) || ChatMessage.ASSISTANT.equals(t.role()))) {
                throw new IllegalArgumentException("messages may only hold user and assistant turns");
            }
        }
        if (req.messages().size() > MAX_TURNS) throw new IllegalArgumentException("at most " + MAX_TURNS + " earlier messages");
        List<ChatMessage> messages = new ArrayList<>();
        if (spec.raw()) {
            if (req.data() != null && !req.data().isNull()) {
                throw new IllegalArgumentException("this agent sends prompts exactly as written, so it takes no data: put it in the prompt");
            }
            if (spec.instructions() != null && !spec.instructions().isBlank()) messages.add(ChatMessage.system(spec.instructions()));
            if (req.instructions() != null && !req.instructions().isBlank()) {
                events.add(new SecurityEvent("caller_instructions_ignored", "low", "this agent does not accept caller instructions", null));
            }
            req.messages().forEach(t -> messages.add(new ChatMessage(t.role(), t.content(), null, null)));
            messages.add(ChatMessage.user(req.prompt() == null ? "" : req.prompt()));
        } else {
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
                var hits = kb.search(req.prompt() == null ? "" : req.prompt(), spec.retrieval().topKOrDefault(), spec.retrieval().modeOrDefault(), req.groups());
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
                rec.span(Span.RETRIEVAL, "retrieve " + kb.name(), Json.text(req.prompt()), found, s, null, null, null);
            }

            messages.add(ChatMessage.system(system.toString()));
            req.messages().forEach(t -> messages.add(new ChatMessage(t.role(), t.content(), null, null)));
            messages.add(ChatMessage.user(user.toString()));
        }
        var ctx = new ApiAgentHook.Context(tenant, spec, req);
        List<ChatMessage> sent = List.copyOf(messages);
        try {
            for (ApiAgentHook h : hooks) {
                sent = List.copyOf(h.before(ctx, sent));
            }
        } catch (ApiAgentHook.Rejected e) {
            return rejected(rec, events, e);
        }
        messages.clear();
        messages.addAll(sent);
        List<String> errors = List.of("no reply");
        JsonNode output = null;
        String model = null;
        for (int attempt = 0; attempt <= spec.maxRepairsOrDefault(); attempt++) {
            var request = new ModelRequest(messages, List.of(), Boolean.TRUE.equals(spec.structuredOutput()) ? spec.outputSchema() : null,
                    spec.temperature(), spec.maxTokens(), spec.reasoningEffort());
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
                return new Result(null, false, List.of(e.getMessage()), null, t, Failure.of(e.attempts()));
            }
            rec.model(routed, s, null);
            model = routed.model();
            var clean = sanitizer.sanitize(routed.reply().text());
            events.addAll(clean.events());
            String text = clean.text() == null ? "" : clean.text();
            output = spec.outputSchema() == null ? Json.text(text) : parse(text);
            try {
                for (ApiAgentHook h : hooks) {
                    output = h.after(ctx, output);
                }
            } catch (ApiAgentHook.Rejected e) {
                return rejected(rec, events, e);
            }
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

    private static Result rejected(TraceRecorder rec, List<SecurityEvent> events, ApiAgentHook.Rejected e) {
        rec.events(events);
        Trace t = rec.build(Trace.ERROR, "rejected by a hook: " + e.getMessage(), null, List.of(), null);
        return new Result(null, false, List.of(e.getMessage()), null, t, Failure.HOOK_REJECTED);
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
