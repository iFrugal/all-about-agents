package com.lazydevs.agents.eval.security;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;
import java.util.function.Function;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.SecurityEvent;
import com.lazydevs.agents.eval.model.ToolCall;
import tools.jackson.databind.JsonNode;

/**
 * Runs tools through the guard. This is the only path from a model's tool request to real code.
 *
 * <p>For each call it checks the policy, asks for approval when needed, runs the tool, wraps untrusted
 * results in spotlight tags, redacts secrets, records injection signals and the call itself, and writes
 * an audit entry. A denied call returns an error message to the model instead of throwing, so the agent
 * can recover and the trace still shows what was attempted.
 */
public final class GuardedToolbox {

    private final ToolGuard guard;
    private final Map<String, BiFunction<JsonNode, RunContext, JsonNode>> impls = new LinkedHashMap<>();
    private final UntrustedContent spotlight;
    private final ApprovalHandler approvals;
    private final SecretRedactor redactor;
    private final AuditLog audit;

    public GuardedToolbox(ToolGuard guard, UntrustedContent spotlight, ApprovalHandler approvals,
                          SecretRedactor redactor, AuditLog audit) {
        this.guard = guard;
        this.spotlight = spotlight;
        this.approvals = approvals;
        this.redactor = redactor;
        this.audit = audit;
    }

    public GuardedToolbox register(String name, Function<JsonNode, JsonNode> impl) {
        return add(name, (args, run) -> impl.apply(args));
    }

    private GuardedToolbox add(String name, BiFunction<JsonNode, RunContext, JsonNode> impl) {
        if (guard.policy(name) == null) {
            throw new IllegalArgumentException("tool '" + name + "' has no policy; add one before registering it");
        }
        impls.put(name, impl);
        return this;
    }

    /** Registers a tool whose policy the guard already holds. */
    public GuardedToolbox register(Tool tool) {
        return add(tool.name(), tool::call);
    }

    public List<ToolPolicy> policies() {
        return guard.tools().stream().map(guard::policy).toList();
    }

    public UntrustedContent spotlight() {
        return spotlight;
    }

    /** What the model sees back from a tool call. */
    public record Result(boolean ok, String text, JsonNode raw) {}

    public Result call(String tool, JsonNode args, RunContext ctx) {
        JsonNode safeArgs = args == null ? Json.object() : args;
        ToolGuard.Decision d = guard.checkWithApproval(tool, safeArgs, ctx, approvals);
        if (d.verdict() != ToolGuard.Verdict.ALLOW) {
            String decision = d.answer() != null ? ToolCall.APPROVAL_DENIED : ToolCall.DENIED;
            ctx.recordCall(new ToolCall(tool, redactor.redact(safeArgs), null, decision, d.reason()));
            auditEntry("tool.denied", tool, safeArgs, d.reason());
            return new Result(false, refusal(d), null);
        }
        BiFunction<JsonNode, RunContext, JsonNode> impl = impls.get(tool);
        if (impl == null) {
            ctx.recordCall(new ToolCall(tool, safeArgs, null, ToolCall.DENIED, "no implementation"));
            return new Result(false, "Tool '" + tool + "' is not available.", null);
        }
        JsonNode result;
        try {
            result = impl.apply(safeArgs, ctx);
        } catch (RuntimeException e) {
            String msg = redactor.redact(String.valueOf(e.getMessage()));
            ctx.recordCall(new ToolCall(tool, redactor.redact(safeArgs), null, ToolCall.ALLOWED, msg));
            auditEntry("tool.error", tool, safeArgs, msg);
            return new Result(false, "Tool error: " + msg, null);
        }
        JsonNode redacted = redactor.redact(result);
        ctx.recordCall(new ToolCall(tool, redactor.redact(safeArgs), redacted, ToolCall.ALLOWED, null));
        auditEntry("tool.executed", tool, safeArgs, d.reason());
        String text = Json.asText(redacted);
        ToolPolicy p = guard.policy(tool);
        if (!p.resultTrusted()) {
            UntrustedContent.Wrapped w = spotlight.wrap("tool:" + tool, text);
            ctx.addUntrusted("tool:" + tool, text);
            for (String s : w.signals()) {
                ctx.event(new SecurityEvent(SecurityEvent.INJECTION_SIGNAL, "medium",
                        "signal '" + s + "' in result of " + tool, tool));
            }
            return new Result(true, w.text(), redacted);
        }
        return new Result(true, text, redacted);
    }

    /** What the model is told about a call that did not run, so that it can tell the user the truth about it. */
    private static String refusal(ToolGuard.Decision d) {
        if (d.answer() == ApprovalHandler.Answer.REFUSED) {
            return "A person refused this call, so it did not run. The decision is final. Do not try it again; tell the user that it was refused.";
        }
        if (d.answer() == ApprovalHandler.Answer.EXPIRED) {
            return "Nobody answered the approval request in time, so this call did not run. Do not try it again in this run; tell the user that nobody answered.";
        }
        return "Tool call refused by policy: " + d.reason();
    }

    private void auditEntry(String type, String tool, JsonNode args, String reason) {
        if (audit != null) {
            var data = Json.object();
            data.put("tool", tool);
            data.set("arguments", redactor.redact(args));
            data.put("reason", reason);
            audit.append(type, "agent", data);
        }
    }
}
