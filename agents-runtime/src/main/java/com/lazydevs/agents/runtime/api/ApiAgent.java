package com.lazydevs.agents.runtime.api;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import com.lazydevs.agents.runtime.kb.KbIndex;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.runtime.model.DeltaSink;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.RedactingDeltaSink;
import com.lazydevs.agents.runtime.router.ModelRouter;
import com.lazydevs.agents.runtime.router.RouteSpec;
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

        /**
         * The request as recorded on the trace: {prompt, data, instructions, messages}, with what the caller left out
         * left out. An eval case takes the same shape, so a promoted case asks the same again.
         */
        public JsonNode toJson() {
            var o = Json.object();
            // Beside earlier turns the prompt is always there: a case with messages alone means that the last one is the prompt.
            if (prompt != null || !messages.isEmpty()) o.put("prompt", prompt == null ? "" : prompt);
            if (data != null && !data.isNull()) o.set("data", data);
            if (instructions != null) o.put("instructions", instructions);
            if (!messages.isEmpty()) {
                var turns = o.putArray("messages");
                messages.forEach(t -> turns.addObject().put("role", t.role()).put("content", t.content()));
            }
            return o;
        }
    }

    public record Turn(String role, String content) {}

    public static final int MAX_TURNS = 100;

    /**
     * Why a call has no valid output. {@code INVALID_OUTPUT}: the model answered but the answer failed the schema.
     * The others: no model answered. {@code RATE_LIMITED} when every model refused for rate limits,
     * {@code UNAVAILABLE} when at least one was down, timed out or had its circuit open, {@code REJECTED} when the
     * providers refused the request itself (authentication, bad request, content filter). A model may have several
     * attempts, because the router waits for a rate limit and asks again; how the last one ended counts.
     */
    public enum Failure {
        INVALID_OUTPUT, RATE_LIMITED, UNAVAILABLE, REJECTED, HOOK_REJECTED, REPLY_REJECTED;

        public String value() {
            return name().toLowerCase(java.util.Locale.ROOT);
        }

        public static Failure of(List<ModelRouter.Attempt> attempts) {
            Map<String, String> last = new LinkedHashMap<>();
            attempts.forEach(a -> last.put(a.model(), a.outcome()));
            if (last.isEmpty()) return UNAVAILABLE;
            if (last.values().stream().allMatch("rate_limited"::equals)) return RATE_LIMITED;
            return last.values().stream().anyMatch(Set.of("timeout", "unavailable", "circuit_open", "error", "rate_limited")::contains) ? UNAVAILABLE : REJECTED;
        }
    }

    /** {@code failure} is null when {@code valid}. */
    public record Result(JsonNode output, boolean valid, List<String> errors, String model, Trace trace, Failure failure) {
        public Result(JsonNode output, boolean valid, List<String> errors, String model, Trace trace) {
            this(output, valid, errors, model, trace, valid ? null : Failure.INVALID_OUTPUT);
        }

        /** What the caller should know about this call besides its output, such as passages it may not see. */
        public List<String> notices() {
            return trace.securityEvents().stream().filter(e -> SecurityEvent.KB_ACCESS_LIMITED.equals(e.type())).map(SecurityEvent::detail).toList();
        }
    }

    /** How much of the caller's data goes into the knowledge base search, in characters, and how much of the earlier turns. */
    static final int MAX_QUERY_DATA = 2000;

    /**
     * What to search for: the prompt, the caller's data and the end of the conversation before it, because a fixed prompt
     * says nothing about this request, and a follow-up such as "and the other one?" nothing without what it follows.
     * Secrets are removed before the text is cut, because half a secret would not be recognized afterwards.
     */
    static String query(Request req) {
        String data = SecretRedactor.global().redact(Json.asText(req.data()));
        if (data.length() > MAX_QUERY_DATA) data = data.substring(0, MAX_QUERY_DATA);
        String earlier = SecretRedactor.global().redact(String.join("\n", req.messages().stream().map(Turn::content).toList()));
        if (earlier.length() > MAX_QUERY_DATA) earlier = earlier.substring(earlier.length() - MAX_QUERY_DATA);
        return ((req.prompt() == null ? "" : req.prompt()) + "\n" + data + "\n" + earlier).strip();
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
        UntrustedContent spot = new UntrustedContent();
        List<SecurityEvent> events = new ArrayList<>();

        for (Turn t : req.messages()) {
            if (t == null || !(ChatMessage.USER.equals(t.role()) || ChatMessage.ASSISTANT.equals(t.role()))) {
                throw new IllegalArgumentException("messages may only hold user and assistant turns");
            }
            if (t.content() == null) throw new IllegalArgumentException("every message needs content");
        }
        if (req.messages().size() > MAX_TURNS) throw new IllegalArgumentException("at most " + MAX_TURNS + " earlier messages");
        TraceRecorder rec = new TraceRecorder(spec.id(), requestId, req.toJson());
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
            if (spec.modelSchema() != null) {
                system.append("\n\n## Output\nReply with a single JSON value that matches this JSON Schema, and nothing else:\n")
                        .append(Json.write(spec.modelSchema()));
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

            messages.add(ChatMessage.system(system.toString()));
            req.messages().forEach(t -> messages.add(new ChatMessage(t.role(), t.content(), null, null)));
            messages.add(ChatMessage.user(user.toString()));
        }
        int[] hookCalls = {0};
        var ctx = new ApiAgentHook.Context(tenant, spec, req, (msgs, schema, o) -> {
            if (++hookCalls[0] > spec.maxHookCallsOrDefault()) {
                throw new IllegalStateException("hooks of " + spec.id() + " made more than " + spec.maxHookCallsOrDefault() + " model calls");
            }
            Instant s = Instant.now();
            var request = new ModelRequest(msgs, List.of(), schema, o.temperature() != null ? o.temperature() : spec.temperature(),
                    o.maxTokens() != null ? o.maxTokens() : spec.maxTokens(), o.reasoningEffort() != null ? o.reasoningEffort() : spec.reasoningEffort(),
                    o.jsonMode());
            RouteSpec route = o.models().isEmpty() ? spec.route() : new RouteSpec(List.of(), o.models(), null, null);
            try {
                var routed = o.timeout() == null ? router.route(route, request, spec.tags(), null, null) : withTimeout(route, request, o.timeout());
                rec.model(routed, s, null);
                return routed.reply();
            } catch (ModelRouter.AllFailed e) {
                rec.failedRoute(e.attempts(), s);
                throw new ApiAgentHook.ModelCallFailed(e.getMessage(), Failure.of(e.attempts()), e.attempts());
            }
        });
        try {
            return run(req, sink, rec, events, messages, ctx);
        } catch (ApiAgentHook.Rejected e) {
            return rejected(rec, events, Failure.HOOK_REJECTED, "rejected by a hook: ", e.getMessage());
        } catch (ApiAgentHook.ModelCallFailed e) {
            rec.events(events);
            Trace t = rec.build(Trace.ERROR, "a hook's model call failed: " + e.getMessage(), null, List.of(), null);
            return new Result(null, false, List.of(e.getMessage()), null, t, e.failure());
        } catch (RuntimeException e) {
            rec.events(events);
            throw new Broken(rec.build(Trace.ERROR, "the call broke: " + (e.getMessage() == null ? e.toString() : e.getMessage()), null, List.of(), null), e);
        }
    }

    /**
     * Something other than a model broke during the call, such as a hook with a bug. The cause says what; the trace holds
     * what was done and paid for before that, so that it can still be counted and looked at.
     */
    public static final class Broken extends RuntimeException {
        private final transient Trace trace;

        Broken(Trace trace, RuntimeException cause) {
            super(trace.error(), cause);
            this.trace = trace;
        }

        public Trace trace() {
            return trace;
        }

        @Override
        public synchronized RuntimeException getCause() {
            return (RuntimeException) super.getCause();
        }
    }

    /**
     * A hook's model call that gives up after {@code timeout}. The call runs on a virtual thread with the caller's
     * tenant, so its rate limits still apply; a call still running at the deadline is interrupted.
     */
    private ModelRouter.Routed withTimeout(RouteSpec route, ModelRequest request, java.time.Duration timeout) throws ModelRouter.AllFailed {
        String tenantNow = com.lazydevs.agents.eval.limit.LlmCallContext.TENANT.isBound() ? com.lazydevs.agents.eval.limit.LlmCallContext.TENANT.get() : null;
        java.util.concurrent.Callable<ModelRouter.Routed> call = () -> router.route(route, request, spec.tags(), null, null);
        java.util.concurrent.Callable<ModelRouter.Routed> bound = tenantNow == null ? call
                : () -> ScopedValue.where(com.lazydevs.agents.eval.limit.LlmCallContext.TENANT, tenantNow).call(call::call);
        var task = new java.util.concurrent.FutureTask<>(bound);
        Thread.ofVirtual().name("hook-model-call").start(task);
        try {
            return task.get(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            task.cancel(true);
            String msg = "a hook's model call took longer than " + timeout;
            throw new ApiAgentHook.ModelCallFailed(msg, Failure.UNAVAILABLE,
                    List.of(new ModelRouter.Attempt(String.join(",", route.fallback()), "timeout", timeout.toMillis(), msg)));
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof ModelRouter.AllFailed f) throw f;
            if (e.getCause() instanceof RuntimeException r) throw r;
            throw new IllegalStateException(e.getCause());
        } catch (InterruptedException e) {
            task.cancel(true);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for a hook's model call", e);
        }
    }

    private Result run(Request req, DeltaSink sink, TraceRecorder rec, List<SecurityEvent> events, List<ChatMessage> messages,
                       ApiAgentHook.Context ctx) {
        List<ChatMessage> sent = List.copyOf(messages);
        for (ApiAgentHook h : hooks) {
            sent = List.copyOf(h.before(ctx, sent));
        }
        messages.clear();
        messages.addAll(sent);
        if (ctx.answered() != null) {
            JsonNode answer = ctx.answered();
            List<String> errors = spec.outputSchema() == null ? List.of() : SchemaValidator.validate(spec.outputSchema(), answer);
            rec.events(events);
            boolean valid = errors.isEmpty();
            Trace t = rec.build(Trace.OK, valid ? null : "a hook's answer failed validation", answer, List.of(), null);
            return new Result(valid ? answer : null, valid, errors.stream().map(e -> "hook answer: " + e).toList(), null, t);
        }
        JsonNode replySchema = spec.modelSchema();
        List<String> errors = List.of("no reply");
        JsonNode output = null;
        String model = null;
        Failure failure = Failure.INVALID_OUTPUT;
        for (int attempt = 0; attempt <= spec.maxRepairsOrDefault(); attempt++) {
            var request = new ModelRequest(messages, List.of(), Boolean.TRUE.equals(spec.structuredOutput()) ? replySchema : null,
                    spec.temperature(), spec.maxTokens(), spec.reasoningEffort(), spec.jsonModeOn());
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
            JsonNode reply = replySchema == null ? Json.text(text) : parse(text);
            errors = replySchema == null ? List.of()
                    : reply == null ? List.of("reply is not valid JSON") : SchemaValidator.validate(replySchema, reply);
            if (!errors.isEmpty() && !hooks.isEmpty()) {
                ctx.replied(model, rec.usage());
                for (ApiAgentHook h : hooks) {
                    JsonNode fixed = h.recover(ctx, text, reply, errors);
                    if (fixed == null) continue;
                    List<String> left = SchemaValidator.validate(replySchema, fixed);
                    if (left.isEmpty()) {
                        reply = fixed;
                        errors = List.of();
                        break;
                    }
                }
            }
            failure = Failure.INVALID_OUTPUT;
            String repair = errors.isEmpty() ? null
                    : "Your reply did not match the required JSON Schema: " + String.join("; ", errors) + ". Reply again with only the corrected JSON.";
            if (errors.isEmpty()) {
                output = reply;
                ctx.replied(model, rec.usage());
                try {
                    for (ApiAgentHook h : hooks) {
                        output = h.after(ctx, output);
                    }
                } catch (ApiAgentHook.ReplyRejected e) {
                    errors = List.of(e.getMessage());
                    failure = Failure.REPLY_REJECTED;
                    repair = "Your reply was not usable: " + e.getMessage() + ". Reply again.";
                }
                if (failure != Failure.REPLY_REJECTED) {
                    // What the hooks return must meet the agent's contract; a model repair cannot fix a hook.
                    if (spec.outputSchema() != null && !hooks.isEmpty()) {
                        errors = output == null ? List.of("a hook returned no output")
                                : SchemaValidator.validate(spec.outputSchema(), output).stream().map(e -> "after hooks: " + e).toList();
                    }
                    break;
                }
            }
            messages.add(ChatMessage.assistant(text, null));
            messages.add(ChatMessage.user(repair));
        }
        rec.events(events);
        boolean valid = errors.isEmpty();
        Trace t = rec.build(Trace.OK, valid ? null : failure == Failure.REPLY_REJECTED ? "a hook rejected the reply" : "output failed validation",
                output, List.of(), null);
        return new Result(valid ? output : null, valid, errors, model, t, valid ? null : failure);
    }

    private static Result rejected(TraceRecorder rec, List<SecurityEvent> events, Failure failure, String prefix, String message) {
        rec.events(events);
        Trace t = rec.build(Trace.ERROR, prefix + message, null, List.of(), null);
        return new Result(null, false, List.of(message), null, t, failure);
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
