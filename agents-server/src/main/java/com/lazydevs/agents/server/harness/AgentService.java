package com.lazydevs.agents.server.harness;

import com.lazydevs.agents.api.agent.AgentDefinition;

import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.AgentRunStore;
import com.lazydevs.agents.api.store.AgentStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.Tool;
import com.lazydevs.agents.eval.security.ToolPolicy;
import com.lazydevs.agents.runtime.agentic.AgenticAgent;
import com.lazydevs.agents.runtime.api.ApiAgent;

/**
 * One entry point for the REST, MCP and CLI layers, delegating to {@link AgentCatalog} (definitions),
 * {@link KnowledgeBaseService} (knowledge bases) and {@link AgentRuntime} (calls and runs). It holds no logic of its
 * own; new code can use those three directly.
 */
@Service
public class AgentService {

    public record Saved(String name, String version, String kind) {}

    public record RunState(String id, String agent, String status, String answer, String traceId,
                           java.sql.Timestamp createdAt, java.sql.Timestamp finishedAt) {
        static RunState of(AgentRunStore.RunState s) {
            return new RunState(s.id(), s.agent(), s.status().value(), s.answer(), s.traceId(), s.createdAt(), s.finishedAt());
        }
    }

    private final AgentCatalog catalog;
    private final KnowledgeBaseService kbs;
    private final AgentRuntime runtime;
    private final PlatformTools platformTools;

    public AgentService(AgentCatalog catalog, KnowledgeBaseService kbs, AgentRuntime runtime, PlatformTools platformTools) {
        this.catalog = catalog;
        this.kbs = kbs;
        this.runtime = runtime;
        this.platformTools = platformTools;
    }

    public Saved save(String tenant, String actor, AgentDefinition def) {
        var s = catalog.save(tenant, actor, def);
        return new Saved(s.name(), s.version(), s.kind());
    }

    /** The version callers get by name: the live one, see {@link AgentCatalog#callable}. */
    public Optional<AgentDefinition> callable(String tenant, String name) {
        return catalog.callable(tenant, name, null);
    }

    public Optional<AgentDefinition> find(String tenant, String name, String version) {
        return catalog.find(tenant, name, version);
    }

    public List<AgentStore.AgentRow> list(String tenant) {
        return catalog.list(tenant);
    }

    public List<ToolPolicy> platformTools(String tenant) {
        return platformTools.forTenant(tenant).values().stream().map(Tool::policy).toList();
    }

    /** A knowledge base over a workspace folder (source type "folder"). */
    public KnowledgeBaseService.KbSaved putKnowledgeBase(String tenant, String actor, String name, String folder, Set<String> access) throws IOException {
        return kbs.put(tenant, actor, name, "folder", Json.object().put("folder", folder), access);
    }

    public ApiAgent.Result invoke(String tenant, String actor, String name, String version, ApiAgent.Request req) {
        return runtime.invoke(tenant, actor, name, version, req);
    }

    public ApiAgent.Result invoke(String tenant, String actor, String name, String version, ApiAgent.Request req,
                                  com.lazydevs.agents.runtime.model.DeltaSink sink) {
        return runtime.invoke(tenant, actor, name, version, req, sink);
    }

    public ApiAgent.Result invokeNow(String tenant, String name, String version, ApiAgent.Request req) {
        return runtime.invokeNow(tenant, name, version, req);
    }

    public AgenticAgent.Run runNow(String tenant, String name, String version, String task, Set<String> groups) {
        return runtime.runNow(tenant, name, version, task, groups);
    }

    public String start(String tenant, String actor, String name, String version, String task, Set<String> groups) {
        return runtime.start(tenant, actor, name, version, task, groups);
    }

    public String restart(String tenant, String actor, String id) {
        return runtime.restart(tenant, actor, id);
    }

    public Optional<RunState> run(String tenant, String id) {
        return runtime.run(tenant, id).map(RunState::of);
    }

    /** Recent agentic runs, newest first; {@code agent} limits it to one agent, any version. */
    public List<RunState> runs(String tenant, String agent, int limit) {
        return runtime.runs(tenant, agent, limit).stream().map(RunState::of).toList();
    }

    public boolean cancel(String tenant, String actor, String id) {
        return runtime.cancel(tenant, actor, id);
    }
}
