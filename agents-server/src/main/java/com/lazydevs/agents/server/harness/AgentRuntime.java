package com.lazydevs.agents.server.harness;

import com.lazydevs.agents.api.agent.AgentDefinition;
import com.lazydevs.agents.providers.ModelCatalog;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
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
import com.lazydevs.agents.runtime.agentic.Cancellation;
import com.lazydevs.agents.runtime.api.ApiAgent;
import com.lazydevs.agents.runtime.kb.KbIndex;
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
    private final AgentRunStore runs;
    private final RunExecutor executor;
    private final ApprovalHandler approvals;
    private final TraceStore traces;
    private final Metering metering;
    private final PlatformAudit audit;
    private final ModelRouter router;
    private final OutputSanitizer sanitizer;

    public AgentRuntime(AgentCatalog catalog, KnowledgeBaseService kbs, AgentRunStore runs, RunExecutor executor, ApprovalHandler approvals,
                        TraceStore traces, Metering metering, PlatformAudit audit, ModelCatalog models,
                        @Value("${agents.harness.link-hosts:}") List<String> linkHosts) {
        this.catalog = catalog;
        this.kbs = kbs;
        this.runs = runs;
        this.executor = executor;
        this.approvals = approvals;
        this.traces = traces;
        this.metering = metering;
        this.audit = audit;
        this.router = new ModelRouter(models::get, Clock.systemUTC());
        this.sanitizer = new OutputSanitizer(new EgressGuard(linkHosts, false, false), SecretRedactor.global());
    }

    // ---- API mode -----------------------------------------------------------------------------------

    public ApiAgent.Result invoke(String tenant, String actor, String name, String version, ApiAgent.Request req) {
        AgentDefinition def = catalog.require(tenant, name, version, AgentDefinition.API);
        metering.check(tenant, 1);
        var res = new ApiAgent(def.api(), router, kb -> kbs.get(tenant, kb), sanitizer).invoke(req);
        metering.recordAgentCall(tenant, res.trace().usage());
        traces.save(tenant, "agent-" + name, res.trace().caseId(), res.trace(), null);
        return res;
    }

    // ---- agentic runs -------------------------------------------------------------------------------

    AgenticAgent agentic(String tenant, AgentDefinition def, Set<String> groups) {
        List<Tool> tools = new ArrayList<>();
        def.tools().forEach(t -> tools.add(t.toTool()));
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

    /** Runs synchronously (used by evals). */
    public AgenticAgent.Run runNow(String tenant, String name, String version, String task) {
        AgentDefinition def = catalog.require(tenant, name, version, AgentDefinition.AGENTIC);
        metering.check(tenant, 1);
        var run = agentic(tenant, def, Set.of()).run(task, new Cancellation());
        metering.recordAgentCall(tenant, run.trace().usage());
        return run;
    }

    public String start(String tenant, String actor, String name, String version, String task, Set<String> groups) {
        AgentDefinition def = catalog.require(tenant, name, version, AgentDefinition.AGENTIC);
        metering.check(tenant, 1);
        AgenticAgent agent = agentic(tenant, def, groups);
        String id = "ar_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        runs.started(id, tenant, def.name() + "@" + def.version(), actor);
        audit.record(tenant, actor, "agent.run", def.name() + "@" + def.version(), Json.object().put("run", id));
        executor.submit(id, cancellation -> {
            String status = "failed", answer = null, traceId = null;
            try {
                var run = agent.run(task, cancellation);
                status = run.status();
                answer = run.answer();
                metering.recordAgentCall(tenant, run.trace().usage());
                traceId = traces.save(tenant, "agent-" + name, id, run.trace(), null);
            } catch (RuntimeException e) {
                answer = SecretRedactor.global().redact(String.valueOf(e.getMessage()));
            } finally {
                runs.finished(id, status, answer, traceId);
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

    public boolean cancel(String tenant, String actor, String id) {
        if (runs.find(tenant, id).isEmpty()) return false;
        boolean cancelled = executor.cancel(id);
        if (cancelled) audit.record(tenant, actor, "agent.cancel", id, null);
        return cancelled;
    }
}
