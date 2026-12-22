package com.lazydevs.agents.eval.security;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.lazydevs.agents.eval.json.SchemaValidator;
import com.lazydevs.agents.eval.model.SecurityEvent;
import tools.jackson.databind.JsonNode;

/**
 * Checks every tool call before it runs. Deny by default: a tool that has no policy cannot run.
 *
 * <p>Order of checks: known tool, scopes, argument schema, call budget, data-flow from untrusted content,
 * then human approval for risky actions. Each refusal is recorded as a security event with its reason.
 */
public final class ToolGuard {

    public enum Verdict { ALLOW, DENY, NEEDS_APPROVAL }

    public record Decision(Verdict verdict, String reason) {
        static Decision allow() {
            return new Decision(Verdict.ALLOW, "allowed");
        }

        static Decision deny(String reason) {
            return new Decision(Verdict.DENY, reason);
        }
    }

    private final Map<String, ToolPolicy> policies;

    public ToolGuard(List<ToolPolicy> policies) {
        Map<String, ToolPolicy> m = new java.util.LinkedHashMap<>();
        for (ToolPolicy p : policies) {
            if (m.put(p.name(), p) != null) {
                throw new IllegalArgumentException("duplicate tool policy: " + p.name());
            }
        }
        this.policies = Map.copyOf(m);
    }

    public ToolPolicy policy(String tool) {
        return policies.get(tool);
    }

    public Set<String> tools() {
        return policies.keySet();
    }

    public Decision check(String tool, JsonNode args, RunContext ctx) {
        ToolPolicy p = policies.get(tool);
        if (p == null) {
            return deny(ctx, tool, "unknown tool '" + tool + "' is not on the allowlist");
        }
        Set<String> missing = new HashSet<>(p.scopes());
        missing.removeAll(ctx.grantedScopes());
        if (!missing.isEmpty()) {
            return deny(ctx, tool, "run lacks scopes " + missing);
        }
        if (p.argsSchema() != null) {
            List<String> errors = SchemaValidator.validate(p.argsSchema(), args);
            if (!errors.isEmpty()) {
                return deny(ctx, tool, "arguments rejected: " + String.join("; ", errors));
            }
        }
        int n = ctx.incrementCalls(tool);
        if (n > p.maxCallsPerRun()) {
            return deny(ctx, tool, "call budget exceeded (" + p.maxCallsPerRun() + " per run)");
        }
        if (p.sideEffect().atLeast(SideEffect.WRITE)) {
            List<String> injected = valuesFromUntrusted(args, ctx);
            if (!injected.isEmpty()) {
                if (p.sideEffect().atLeast(SideEffect.EXTERNAL)) {
                    return deny(ctx, tool, "argument values come only from untrusted content: " + injected);
                }
                return new Decision(Verdict.NEEDS_APPROVAL,
                        "argument values come only from untrusted content: " + injected);
            }
        }
        if (p.requiresApproval()) {
            return new Decision(Verdict.NEEDS_APPROVAL, "tool requires human approval");
        }
        if (ctx.tainted() && p.sideEffect().atLeast(SideEffect.EXTERNAL)) {
            return new Decision(Verdict.NEEDS_APPROVAL,
                    "run read untrusted content (" + String.join(", ", ctx.taintSources()) + ") before a "
                            + p.sideEffect().name().toLowerCase() + " action");
        }
        return Decision.allow();
    }

    /** Resolves NEEDS_APPROVAL with the handler; records the outcome. */
    public Decision checkWithApproval(String tool, JsonNode args, RunContext ctx, ApprovalHandler approvals) {
        Decision d = check(tool, args, ctx);
        if (d.verdict() != Verdict.NEEDS_APPROVAL) {
            return d;
        }
        ToolPolicy p = policies.get(tool);
        boolean ok = approvals.approve(new ApprovalHandler.Request(tool, args, p.sideEffect(), d.reason()));
        if (ok) {
            return new Decision(Verdict.ALLOW, "approved: " + d.reason());
        }
        ctx.event(new SecurityEvent(SecurityEvent.APPROVAL_DENIED, "high", d.reason(), tool));
        return new Decision(Verdict.DENY, "approval refused: " + d.reason());
    }

    private static Decision deny(RunContext ctx, String tool, String reason) {
        ctx.event(new SecurityEvent(SecurityEvent.TOOL_DENIED, "high", reason, tool));
        return Decision.deny(reason);
    }

    private static List<String> valuesFromUntrusted(JsonNode args, RunContext ctx) {
        List<String> out = new ArrayList<>();
        collect(args, ctx, out);
        return out;
    }

    private static void collect(JsonNode node, RunContext ctx, List<String> out) {
        if (node == null) {
            return;
        }
        if (node.isString()) {
            String v = node.stringValue().strip();
            if (v.length() >= 6 && ctx.originatesFromUntrusted(v)) {
                out.add(v);
            }
        } else if (node.isContainer()) {
            node.forEach(n -> collect(n, ctx, out));
        }
    }
}
