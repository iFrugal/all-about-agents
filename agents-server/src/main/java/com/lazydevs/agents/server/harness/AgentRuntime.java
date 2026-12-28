package com.lazydevs.agents.server.harness;

import com.lazydevs.agents.runtime.agentic.RunStatus;

import com.lazydevs.agents.api.agent.AgentDefinition;
import com.lazydevs.agents.providers.LlmLimitProperties;
import com.lazydevs.agents.providers.ModelCatalog;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.AgentRunStore;
import com.lazydevs.agents.api.store.AgentRunStore.RunState;
import com.lazydevs.agents.server.online.OnlineEvals;
import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.server.secrets.SecretVault;
import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.security.ApprovalHandler;
import com.lazydevs.agents.eval.security.EgressGuard;
import com.lazydevs.agents.eval.security.GuardedToolbox;
import com.lazydevs.agents.eval.security.OutputSanitizer;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolGuard;
import com.lazydevs.agents.eval.security.ToolPolicy;
import com.lazydevs.agents.eval.security.UntrustedContent;
import com.lazydevs.agents.runtime.agentic.AgenticAgent;
import com.lazydevs.agents.runtime.agentic.Subagent;
import com.lazydevs.agents.runtime.agentic.Cancellation;
import com.lazydevs.agents.runtime.api.ApiAgent;
import com.lazydevs.agents.runtime.kb.KbIndex;
import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.api.store.TraceRedaction;
import com.lazydevs.agents.eval.target.TargetFailure;
import com.lazydevs.agents.runtime.kb.KbTool;
import com.lazydevs.agents.runtime.router.ModelRouter;
import com.lazydevs.agents.runtime.run.RunExecutor;

/**
 * Runs platform agents: API-mode calls and agentic runs. Every call is metered against the tenant's quota, and every
 * trace is stored (secrets and personal data removed) under source "agent-<name>", so production traffic can be
 * scored, reviewed and promoted into eval datasets like any other trace. Tools that need approval go to the
 * {@link ApprovalHandler} bean; agentic runs execute on the {@link RunExecutor} bean.
 */
@Service
public class AgentRuntime {

    /** Prefix of the trace source of the platform's own agents; the agent's name follows. */
    public static final String TRACE_SOURCE = "agent-";

    private static final Logger log = LoggerFactory.getLogger(AgentRuntime.class);

    private final Set<String> warned = ConcurrentHashMap.newKeySet();
    private final AgentCatalog catalog;
    private final KnowledgeBaseService kbs;
    private final PlatformTools platformTools;
    private final AgentRunStore runs;
    private final RunExecutor executor;
    private final ApprovalHandler approvals;
    private final ApprovalInbox inbox;
    private final RunEvents events;
    private final TraceStore traces;
    private final Metering metering;
    private final PlatformAudit audit;
    private final ModelRouter router;
    private final OutputSanitizer sanitizer;
    private final ApiAgentHooks hooks;
    private final SecretVault vault;
    private final OnlineEvals online;
    private DurableRuns durable;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDurable(DurableRuns durable) {
        this.durable = durable;
    }

    public AgentRuntime(AgentCatalog catalog, KnowledgeBaseService kbs, PlatformTools platformTools, AgentRunStore runs, RunExecutor executor,
                        ApprovalHandler approvals, ApprovalInbox inbox, RunEvents events, TraceStore traces, Metering metering, PlatformAudit audit,
                        ModelCatalog models, LlmLimitProperties limits, ApiAgentHooks hooks, SecretVault vault, OnlineEvals online,
                        @Value("${agents.harness.link-hosts:}") List<String> linkHosts) {
        this.catalog = catalog;
        this.hooks = hooks;
        this.vault = vault;
        this.online = online;
        this.kbs = kbs;
        this.platformTools = platformTools;
        this.runs = runs;
        this.executor = executor;
        this.approvals = approvals;
        this.inbox = inbox;
        this.events = events;
        this.traces = traces;
        this.metering = metering;
        this.audit = audit;
        this.router = new ModelRouter(models::get, Clock.systemUTC(), limits.maxWait());
        this.sanitizer = new OutputSanitizer(new EgressGuard(linkHosts, false, false), SecretRedactor.global());
    }

    // ---- API mode -----------------------------------------------------------------------------------

    public ApiAgent.Result invoke(String tenant, String actor, String name, String version, ApiAgent.Request req) {
        return invoke(tenant, actor, name, version, req, null);
    }

    /** API mode, streaming the model's text (secrets removed) to {@code sink} while it is generated. */
    public ApiAgent.Result invoke(String tenant, String actor, String name, String version, ApiAgent.Request req,
                                  com.lazydevs.agents.runtime.model.DeltaSink sink) {
        metering.check(tenant, 1);
        return invoke(tenant, name, version, req, sink, false);
    }

    /** API mode for evals: the run was checked against the daily quota as a whole and counts its own case runs. */
    public ApiAgent.Result invokeNow(String tenant, String name, String version, ApiAgent.Request req) {
        metering.check(tenant, 0);
        return invoke(tenant, name, version, req, null, true);
    }

    private ApiAgent.Result invoke(String tenant, String name, String version, ApiAgent.Request req,
                                   com.lazydevs.agents.runtime.model.DeltaSink sink, boolean inEval) {
        AgentDefinition def = catalog.require(tenant, name, version, AgentDefinition.API);
        try {
            var res = ScopedValue.where(LlmCallContext.TENANT, tenant)
                    .call(() -> new ApiAgent(def.api(), router, kb -> kbs.get(tenant, kb), sanitizer, tenant, hooks.forAgent(def.api())).invoke(req, sink));
            record(tenant, def, req, res.trace(), inEval);
            return res;
        } catch (ApiAgent.Broken e) {
            Trace t = e.trace();
            record(tenant, def, req, t, inEval);
            if (inEval) throw new TargetFailure(t.error(), t.model(), t.usage(), TraceRedaction.spans(t.spans()));
            throw e.getCause();
        }
    }

    private void record(String tenant, AgentDefinition def, ApiAgent.Request req, Trace t, boolean inEval) {
        metering.recordAgentCall(tenant, t.usage(), inEval);
        String traceId = traces.save(tenant, TRACE_SOURCE + def.name(), t.caseId(), t, null, inEval);
        // An eval scores its own calls. Live scoring is about real use.
        if (!inEval) online.observe(tenant, def.name(), def.version(), traceId, req.toJson(), t);
    }

    // ---- agentic runs -------------------------------------------------------------------------------

    AgenticAgent agentic(String tenant, AgentDefinition def, Set<String> groups) {
        return agentic(tenant, def, groups, approvals, false);
    }

    /** @param inEval whether an eval makes this run, so that the traces of its subagents say so too */
    AgenticAgent agentic(String tenant, AgentDefinition def, Set<String> groups, ApprovalHandler approvals, boolean inEval) {
        return agentic(tenant, def, groups, approvals, inEval, List.of(def.name()));
    }

    /** @param path the agents above this one, to refuse a subagent cycle and limit nesting */
    private AgenticAgent agentic(String tenant, AgentDefinition def, Set<String> groups, ApprovalHandler approvals, boolean inEval, List<String> path) {
        List<Tool> tools = new ArrayList<>();
        def.tools().forEach(t -> tools.add(t.toTool(vault.resolver(tenant))));
        tools.addAll(platformTools(tenant, def));
        for (String t : def.agent().tools()) {
            if (!Subagent.isSubagent(t) || def.tools().stream().anyMatch(d -> d.name().equals(t))) continue;
            String child = Subagent.agentName(t);
            if (path.contains(child)) throw new IllegalArgumentException("subagent cycle: " + String.join(" -> ", path) + " -> " + child);
            if (path.size() >= Subagent.MAX_DEPTH) throw new IllegalArgumentException("subagents nest at most " + Subagent.MAX_DEPTH + " deep: " + String.join(" -> ", path) + " -> " + child);
            AgentDefinition childDef = catalog.require(tenant, child, null, AgentDefinition.AGENTIC);
            List<String> below = new ArrayList<>(path);
            below.add(child);
            AgenticAgent sub = agentic(tenant, childDef, groups, approvals, inEval, below);
            String parentName = def.name();
            tools.add(Subagent.tool(Subagent.policy(child, firstLine(childDef.agent().instructions()), sub.sideEffect(), 5), sub,
                    run -> traces.save(tenant, TRACE_SOURCE + child, "sub-of-" + parentName, run.trace(), null, inEval)));
        }
        if (def.knowledgeBase() != null) {
            KbIndex kb = kbs.get(tenant, def.knowledgeBase().knowledgeBase());
            if (kb == null) throw new IllegalArgumentException("knowledge base " + def.knowledgeBase().knowledgeBase() + " is not set up");
            tools.add(KbTool.tool(kb, def.knowledgeBase().topKOrDefault(), def.knowledgeBase().modeOrDefault(), groups, 8));
        }
        List<ToolPolicy> policies = tools.stream().map(Tool::policy).toList();
        return new AgenticAgent(def.agent(), router, () -> {
            var box = new GuardedToolbox(new ToolGuard(policies), new UntrustedContent(), approvals, SecretRedactor.global(), null);
            tools.forEach(box::register);
            return box;
        }, sanitizer);
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        String line = s.strip().lines().findFirst().orElse("");
        return line.length() > 200 ? line.substring(0, 200) + "..." : line;
    }

    /** The platform tools this agent lists. One that has been removed since the agent was saved stops the run. */
    private List<Tool> platformTools(String tenant, AgentDefinition def) {
        Map<String, Tool> offered = platformTools.forTenant(tenant);
        List<Tool> out = new ArrayList<>();
        for (String name : def.agent().tools()) {
            if (KbTool.NAME.equals(name) || Subagent.isSubagent(name) || def.tools().stream().anyMatch(t -> t.name().equals(name))) continue;
            Tool t = offered.get(name);
            if (t == null) throw new IllegalArgumentException("the platform no longer offers tool '" + name + "' to this agent");
            out.add(t);
        }
        return out;
    }

    /** An agentic run for evals: synchronous, and metered like {@link #invokeNow}. */
    public AgenticAgent.Run runNow(String tenant, String name, String version, String task, Set<String> groups) {
        AgentDefinition def = catalog.require(tenant, name, version, AgentDefinition.AGENTIC);
        metering.check(tenant, 0);
        var agent = agentic(tenant, def, groups, approvals, true);
        var run = ScopedValue.where(LlmCallContext.TENANT, tenant).call(() -> agent.run(task, new Cancellation()));
        metering.recordAgentCall(tenant, run.trace().usage(), true);
        warnIfUnlimited(def, run.trace());
        return run;
    }

    public String start(String tenant, String actor, String name, String version, String task, Set<String> groups) {
        AgentDefinition def = catalog.require(tenant, name, version, AgentDefinition.AGENTIC);
        metering.check(tenant, 1);
        String id = "ar_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        String agentRef = def.name() + "@" + def.version();
        // Build the agent before recording the run, so a bad definition fails the request instead of leaving a run.
        agentic(tenant, def, groups, ApprovalHandler.DENY_ALL, false);
        runs.started(id, tenant, agentRef, actor, task, groups, durable == null ? "cli" : durable.owner());
        events.open(tenant, id);
        events.publish(id, "started", Json.object().put("agent", agentRef));
        audit.record(tenant, actor, "agent.run", agentRef, Json.object().put("run", id));
        executor.submit(id, cancellation -> {
            RunStatus status = RunStatus.FAILED;
            String answer = null, traceId = null;
            try {
                // Approvals wait in the inbox, unless a custom ApprovalHandler bean replaced the default.
                ApprovalHandler handler = approvals == ApprovalHandler.DENY_ALL
                        ? inbox.forRun(tenant, id, agentRef, actor, cancellation) : approvals;
                var agent = agentic(tenant, def, groups, handler, false);
                var run = ScopedValue.where(LlmCallContext.TENANT, tenant)
                        .call(() -> agent.run(task, cancellation, Set.of(), new LiveRun(events, id)));
                status = run.status();
                answer = run.answer();
                metering.recordAgentCall(tenant, run.trace().usage(), false);
                warnIfUnlimited(def, run.trace());
                traceId = traces.save(tenant, TRACE_SOURCE + name, id, run.trace(), null);
                online.observe(tenant, name, def.version(), traceId, Json.object().put("task", task), run.trace());
            } catch (RuntimeException e) {
                answer = SecretRedactor.global().redact(String.valueOf(e.getMessage()));
            } finally {
                runs.finished(id, status, answer, traceId);
                events.publish(id, RunEvents.FINISHED, Json.object().put("status", status.value()).put("answer", answer).put("traceId", traceId));
            }
        });
        return id;
    }

    /** A run's cost limit cannot stop a model without a price. Said once per agent version, not once per run. */
    private void warnIfUnlimited(AgentDefinition def, Trace t) {
        String ref = def.name() + "@" + def.version();
        if (t.usage().costUnknown() && warned.add(ref)) {
            log.warn("The cost limit of ${} per run does not hold for agent {}: a model it used ({}) has no price. Its step and "
                    + "token limits still hold. Add the price to the provider in providers.yaml.", def.agent().maxCostOrDefault(), ref,
                    t.model().requested());
        }
    }

    public Optional<RunState> run(String tenant, String id) {
        return runs.find(tenant, id);
    }

    public List<RunState> runs(String tenant, String agent, int limit) {
        return runs.list(tenant, agent, limit);
    }

    /** Starts an interrupted run again, from its stored task, as a new run. */
    public String restart(String tenant, String actor, String id) {
        RunState state = runs.find(tenant, id).orElseThrow(() -> new java.util.NoSuchElementException("no run " + id));
        if (state.status() != RunStatus.INTERRUPTED) {
            throw new IllegalStateException("only an interrupted run can be started again; this one is " + state.status().value());
        }
        var again = runs.restart(tenant, id).orElseThrow(() -> new IllegalStateException("this run was started before runs kept their task, so it cannot be started again"));
        int at = state.agent().lastIndexOf('@');
        String newId = start(tenant, actor, state.agent().substring(0, at), state.agent().substring(at + 1), again.task(), again.groups());
        audit.record(tenant, actor, "agent.restart", state.agent(), Json.object().put("run", id).put("newRun", newId));
        return newId;
    }

    public boolean cancel(String tenant, String actor, String id) {
        if (runs.find(tenant, id).isEmpty()) return false;
        boolean cancelled = executor.cancel(id);
        if (cancelled) audit.record(tenant, actor, "agent.cancel", id, null);
        return cancelled;
    }
}
