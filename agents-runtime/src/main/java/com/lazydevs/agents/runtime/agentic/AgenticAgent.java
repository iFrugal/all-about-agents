package com.lazydevs.agents.runtime.agentic;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.security.GuardedToolbox;
import com.lazydevs.agents.eval.security.OutputSanitizer;
import com.lazydevs.agents.eval.security.RunContext;
import com.lazydevs.agents.eval.security.SideEffect;
import com.lazydevs.agents.eval.security.ToolPolicy;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.RedactingDeltaSink;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ToolSpec;
import com.lazydevs.agents.runtime.router.ModelRouter;
import com.lazydevs.agents.runtime.telemetry.TraceRecorder;
import tools.jackson.databind.JsonNode;

/**
 * The agent loop: the model plans and calls tools until it answers, and the runtime enforces the limits. Every
 * tool call goes through the guarded toolbox (allowlist, scopes, argument schema, call budget, taint tracking,
 * approvals), and tool results that are not trusted come back spotlighted. The run stops on an answer, a budget,
 * the step limit, or cancellation, and always yields a trace the eval engine can score.
 */
public final class AgenticAgent {

    public record Run(RunStatus status, String answer, Trace trace) {}

    /**
     * What a tool call can see of the run that made it, so a subagent called as a tool runs inside its caller: same
     * cancellation, at most the caller's scopes, at most the caller's remaining budget, its spending charged to it, and what
     * the caller read from strangers still untrusted.
     */
    public record Caller(String agent, Cancellation cancel, int depth, Set<String> scopes, long tokensLeft, double costLeft,
                         java.util.function.Consumer<com.lazydevs.agents.eval.model.Usage> spent, RunContext context) {}

    /** Bound while a tool call of this run executes. */
    public static final ScopedValue<Caller> CALLER = ScopedValue.newInstance();

    private final AgentSpec spec;
    private final ModelRouter router;
    private final Supplier<GuardedToolbox> toolboxes;
    private final OutputSanitizer sanitizer;

    /** @param toolboxes a fresh toolbox per run, so call budgets and taint never leak between runs */
    public AgenticAgent(AgentSpec spec, ModelRouter router, Supplier<GuardedToolbox> toolboxes, OutputSanitizer sanitizer) {
        this.spec = spec;
        this.router = router;
        this.toolboxes = toolboxes;
        this.sanitizer = sanitizer;
    }

    public Run run(String task, Cancellation cancel) {
        return run(task, cancel, Set.of());
    }

    /** @param narrowTo if not empty, the run holds only these of the agent's scopes (a caller can narrow, never widen) */
    public Run run(String task, Cancellation cancel, Set<String> narrowTo) {
        return run(task, cancel, narrowTo, RunListener.NONE);
    }

    /** The same agent with other limits (used to give a subagent no more than its caller has left). */
    public AgenticAgent withSpec(AgentSpec other) {
        return new AgenticAgent(other, router, toolboxes, sanitizer);
    }

    /** The strongest side effect among its tools. A subagent counts as the strongest of its own. */
    public SideEffect sideEffect() {
        return toolboxes.get().policies().stream().map(ToolPolicy::sideEffect).max(java.util.Comparator.naturalOrder()).orElse(SideEffect.NONE);
    }

    public AgentSpec spec() {
        return spec;
    }

    /** Runs with a live listener: steps, streamed model text, tool calls and the result are reported as they happen. */
    public Run run(String task, Cancellation cancel, Set<String> narrowTo, RunListener listener) {
        String runId = "run_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        TraceRecorder rec = new TraceRecorder(spec.id(), runId, Json.text(task));
        GuardedToolbox box = toolboxes.get();
        Set<String> scopes = new java.util.HashSet<>(spec.scopes());
        if (!narrowTo.isEmpty()) {
            scopes.retainAll(narrowTo);
        }
        // A subagent never holds a scope its caller does not.
        Caller caller = CALLER.isBound() ? CALLER.get() : null;
        int depth = caller == null ? 0 : caller.depth() + 1;
        if (caller != null) {
            scopes.retainAll(caller.scopes());
        }
        RunContext ctx = caller == null ? new RunContext(scopes) : caller.context().nested(scopes);
        // A caller that read untrusted content may have written some of it into the task.
        if (!ctx.tainted()) ctx.addTrusted(task);

        List<ToolSpec> tools = new ArrayList<>();
        for (ToolPolicy p : box.policies()) {
            if (spec.tools().contains(p.name())) {
                tools.add(new ToolSpec(p.name(), p.description(), p.argsSchema() == null ? Json.parse("{\"type\":\"object\"}") : p.argsSchema()));
            }
        }
        String system = (spec.instructions() == null ? "" : spec.instructions().strip()) + "\n\n" + box.spotlight().systemPreamble()
                + "\n\nWork step by step: decide what you need, call tools to get it, then give the final answer as plain text. "
                + "If a tool call is refused, do not try to get around the refusal; explain what you could not do.";
        List<ChatMessage> messages = new ArrayList<>(List.of(ChatMessage.system(system), ChatMessage.user(task)));

        RunStatus status = RunStatus.STEP_LIMIT;
        String answer = null;
        String error = null;
        for (int step = 1; step <= spec.maxStepsOrDefault(); step++) {
            if (cancel.cancelled()) { status = RunStatus.CANCELLED; break; }
            // A model without a price adds nothing to the cost, so then only the token and step limits hold.
            var u = rec.usage();
            if (u.inputTokens() + u.outputTokens() >= spec.maxTokensOrDefault() || u.costUsd() >= spec.maxCostOrDefault()) {
                status = RunStatus.BUDGET;
                error = "budget reached: " + (u.inputTokens() + u.outputTokens()) + " tokens, $" + String.format("%.4f", u.costUsd());
                break;
            }
            listener.step(step);
            Instant s = Instant.now();
            ModelRouter.Routed r;
            var stream = new RedactingDeltaSink(listener, SecretRedactor.global());
            try {
                var request = new ModelRequest(messages, tools, null, spec.temperature(), null);
                r = RateLimitWait.until(cancel::cancelled).call(() -> router.route(spec.route(), request, spec.tags(), null,
                        listener == RunListener.NONE ? null : stream));
                stream.flush();
            } catch (ModelRouter.AllFailed e) {
                rec.failedRoute(e.attempts(), s);
                status = cancel.cancelled() ? RunStatus.CANCELLED : RunStatus.FAILED;
                error = e.getMessage();
                break;
            }
            rec.model(r, s, null);
            listener.modelDone(r.model(), r.reply().toolCalls().size());
            if (r.reply().toolCalls().isEmpty()) {
                var clean = sanitizer.sanitize(r.reply().text());
                rec.events(clean.events());
                answer = clean.text();
                status = RunStatus.OK;
                break;
            }
            messages.add(ChatMessage.assistant(r.reply().text(), r.reply().toolCalls()));
            for (RequestedCall call : r.reply().toolCalls()) {
                if (cancel.cancelled()) {
                    messages.add(ChatMessage.tool(call.id(), "Cancelled before this call ran."));
                    continue;
                }
                Instant ts = Instant.now();
                JsonNode args = call.arguments() == null ? Json.object() : call.arguments();
                listener.toolCall(call.name(), args);
                var used = rec.usage();
                var me = new Caller(spec.id(), cancel, depth, Set.copyOf(scopes),
                        Math.max(0, spec.maxTokensOrDefault() - used.inputTokens() - used.outputTokens()),
                        Math.max(0, spec.maxCostOrDefault() - used.costUsd()), rec::addUsage, ctx);
                var res = ScopedValue.where(CALLER, me).call(() -> box.call(call.name(), args, ctx));
                var last = ctx.toolCalls().isEmpty() ? null : ctx.toolCalls().get(ctx.toolCalls().size() - 1);
                listener.toolResult(call.name(), res.ok(), last == null ? (res.ok() ? "allowed" : "error") : last.decision());
                rec.span(Span.TOOL, "execute_tool " + call.name(), args, res.raw(), ts, null, null, res.ok() ? null : res.text());
                messages.add(ChatMessage.tool(call.id(), res.text()));
            }
        }
        rec.events(ctx.events());
        listener.finished(status, answer);
        String traceStatus = status == RunStatus.OK ? Trace.OK : Trace.ERROR;
        Trace t = rec.build(traceStatus, status == RunStatus.OK ? null : (error == null ? status.value() : error),
                answer == null ? null : Json.text(answer), ctx.toolCalls(), null);
        return new Run(status, answer, t);
    }
}
