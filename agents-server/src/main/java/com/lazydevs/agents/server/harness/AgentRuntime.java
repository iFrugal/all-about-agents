package com.lazydevs.agents.server.harness;

import com.lazydevs.agents.runtime.agentic.RunStatus;

import com.lazydevs.agents.api.agent.AgentDefinition;
import com.lazydevs.agents.providers.ModelCatalog;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.AgentRunStore;
import com.lazydevs.agents.api.store.AgentRunStore.RunState;
import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.eval.json.Json;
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
    private final com.lazydevs.agents.server.secrets.SecretVault vault;
    private final com.lazydevs.agents.server.online.OnlineEvals online;
    private DurableRuns durable;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setDurable(DurableRuns durable) {
        this.durable = durable;
    }

    public AgentRuntime(AgentCatalog catalog, KnowledgeBaseService kbs, PlatformTools platformTools, AgentRunStore runs, RunExecutor executor,
                        ApprovalHandler approvals, ApprovalInbox inbox, RunEvents events, TraceStore traces, Metering metering, PlatformAudit audit,
                        ModelCatalog models, ApiAgentHooks hooks, com.lazydevs.agents.server.secrets.SecretVault vault,
                        com.lazydevs.agents.server.online.OnlineEvals online, @Value("${agents.harness.link-hosts:}") List<String> linkHosts) {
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
        this.router = new ModelRouter(models::get, Clock.systemUTC());
        this.sanitizer = new OutputSanitizer(new EgressGuard(linkHosts, false, false), SecretRedactor.global());
    }

    // ---- API mode -----------------------------------------------------------------------------------

    public ApiAgent.Result invoke(String tenant, String actor, String name, String version, ApiAgent.Request req) {
        return invoke(tenant, actor, name, version, req, null);
    }

    /** API mode, streaming the model's text (secrets removed) to {@code sink} while it is generated. */
    public ApiAgent.Result invoke(String tenant, String actor, String name, String version, ApiAgent.Request req,
                                  com.lazydevs.agents.runtime.model.DeltaSink sink) {
        AgentDefinition def = catalog.require(tenant, name, version, AgentDefinition.API);
        metering.check(tenant, 1);
        var res = ScopedValue.where(LlmCallContext.TENANT, tenant)
                .call(() -> new ApiAgent(def.api(), router, kb -> kbs.get(tenant, kb), sanitizer, tenant, hooks.forAgent(def.api())).invoke(req, sink));
        metering.recordAgentCall(tenant, res.trace().usage());
        String traceId = traces.save(tenant, "agent-" + name, res.trace().caseId(), res.trace(), null);
        var input = Json.object().put("prompt", req.prompt());
        if (req.instructions() != null) input.put("instructions", req.instructions());
        if (req.data() != null) input.set("data", req.data());
        online.observe(tenant, name, def.version(), traceId, input, res.trace());
        return res;
    }

    // ---- agentic runs -------------------------------------------------------------------------------

    AgenticAgent agentic(String tenant, AgentDefinition def, Set<String> groups) {
        return agentic(tenant, def, groups, approvals);
    }

    AgenticAgent agentic(String tenant, AgentDefinition def, Set<String> groups, ApprovalHandler approvals) {
        return agentic(tenant, def, groups, approvals, List.of(def.name()));
    }

    /** @param path the agents above this one, to refuse a subagent cycle and limit nesting */
    private AgenticAgent agentic(String tenant, AgentDefinition def, Set<String> groups, ApprovalHandler approvals, List<String> path) {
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
            AgenticAgent sub = agentic(tenant, childDef, groups, approvals, below);
            var effect = com.lazydevs.agents.eval.security.SideEffect.NONE;
            for (Tool ct : subTools(tenant, childDef)) if (ct.policy().sideEffect().compareTo(effect) > 0) effect = ct.policy().sideEffect();
            String parentName = def.name();
            tools.add(Subagent.tool(Subagent.policy(child, firstLine(childDef.agent().instructions()), effect, 5), sub,
                    run -> traces.save(tenant, "agent-" + child, "sub-of-" + parentName, run.trace(), null)));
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

    /** The tools a subagent itself holds, to rate the side effect of calling it (subagents count as their own tools). */
    private List<Tool> subTools(String tenant, AgentDefinition def) {
        List<Tool> out = new ArrayList<>(platformTools(tenant, def));
        def.tools().forEach(t -> out.add(t.toTool(vault.resolver(tenant))));
        if (def.knowledgeBase() != null) out.add(Tool.of(KbTool.policy(8), a -> a));
        return out;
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

    /** Runs synchronously (used by evals). */
    public AgenticAgent.Run runNow(String tenant, String name, String version, String task) {
        AgentDefinition def = catalog.require(tenant, name, version, AgentDefinition.AGENTIC);
        metering.check(tenant, 1);
        var agent = agentic(tenant, def, Set.of());
        var run = ScopedValue.where(LlmCallContext.TENANT, tenant).call(() -> agent.run(task, new Cancellation()));
        metering.recordAgentCall(tenant, run.trace().usage());
        return run;
    }

    public String start(String tenant, String actor, String name, String version, String task, Set<String> groups) {
        AgentDefinition def = catalog.require(tenant, name, version, AgentDefinition.AGENTIC);
        metering.check(tenant, 1);
        String id = "ar_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        String agentRef = def.name() + "@" + def.version();
        // Build the agent before recording the run, so a bad definition fails the request instead of leaving a run.
        agentic(tenant, def, groups, ApprovalHandler.DENY_ALL);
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
                var agent = agentic(tenant, def, groups, handler);
                var run = ScopedValue.where(LlmCallContext.TENANT, tenant)
                        .call(() -> agent.run(task, cancellation, Set.of(), new LiveRun(events, id)));
                status = run.status();
                answer = run.answer();
                metering.recordAgentCall(tenant, run.trace().usage());
                traceId = traces.save(tenant, "agent-" + name, id, run.trace(), null);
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
