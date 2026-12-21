package dev.agentrel.app.harness;

import java.io.IOException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

import dev.agentrel.app.platform.Metering;
import dev.agentrel.app.service.Workspace;
import dev.agentrel.app.store.TraceStore;
import dev.agentrel.app.tenancy.PlatformAudit;
import dev.agentrel.core.json.Json;
import dev.agentrel.core.security.ApprovalHandler;
import dev.agentrel.core.security.EgressGuard;
import dev.agentrel.core.security.GuardedToolbox;
import dev.agentrel.core.security.OutputSanitizer;
import dev.agentrel.core.security.SecretRedactor;
import dev.agentrel.core.security.ToolGuard;
import dev.agentrel.core.security.ToolPolicy;
import dev.agentrel.core.security.UntrustedContent;
import dev.agentrel.harness.agentic.AgenticAgent;
import dev.agentrel.harness.agentic.Cancellation;
import dev.agentrel.harness.api.ApiAgent;
import dev.agentrel.harness.kb.Chunker;
import dev.agentrel.harness.kb.FolderSource;
import dev.agentrel.harness.kb.HashingEmbedder;
import dev.agentrel.harness.kb.KbTool;
import dev.agentrel.harness.kb.KnowledgeBase;
import dev.agentrel.harness.router.ModelRouter;

/**
 * The harness platform: versioned agent definitions per tenant, knowledge bases, API-mode calls and agentic
 * runs. Every call is metered against the tenant's quota, and every trace is stored (with secrets and personal
 * data removed) under source "agent-<name>", so production traffic can be scored, reviewed and promoted into
 * eval datasets like any other trace. Agentic runs have no approver attached, so tools that need approval are
 * refused; a person-in-the-loop approval queue plugs in through ApprovalHandler.
 */
@Service
public class AgentService {

    public record Saved(String name, String version, String kind) {}

    public record RunState(String id, String agent, String status, String answer, String traceId, Timestamp createdAt, Timestamp finishedAt) {}

    private final JdbcClient jdbc;
    private final ModelCatalog catalog;
    private final TraceStore traces;
    private final Metering metering;
    private final PlatformAudit audit;
    private final Workspace workspace;
    private final ModelRouter router;
    private final OutputSanitizer sanitizer;
    private final Map<String, KnowledgeBase> kbs = new ConcurrentHashMap<>();
    private final Map<String, Cancellation> running = new ConcurrentHashMap<>();

    public AgentService(JdbcClient jdbc, ModelCatalog catalog, TraceStore traces, Metering metering, PlatformAudit audit, Workspace workspace,
                        @Value("${aeval.harness.link-hosts:}") List<String> linkHosts) {
        this.jdbc = jdbc;
        this.catalog = catalog;
        this.traces = traces;
        this.metering = metering;
        this.audit = audit;
        this.workspace = workspace;
        this.router = new ModelRouter(catalog::get, Clock.systemUTC());
        this.sanitizer = new OutputSanitizer(new EgressGuard(linkHosts, false, false), SecretRedactor.global());
    }

    // ---- definitions --------------------------------------------------------------------------------

    /** Saves a new version. Versions are immutable: saving the same name and version twice is refused. */
    public Saved save(String tenant, String actor, AgentDefinition def) {
        def.validate();
        int exists = jdbc.sql("select count(*) from agents where tenant_id = ? and name = ? and version = ?")
                .params(tenant, def.name(), def.version()).query(Integer.class).single();
        if (exists > 0) {
            throw new IllegalArgumentException("agent " + def.name() + "@" + def.version() + " already exists; save a new version");
        }
        jdbc.sql("insert into agents (tenant_id, name, version, kind, spec_json, created_by) values (?, ?, ?, ?, ?, ?)")
                .params(tenant, def.name(), def.version(), def.kind(), Json.write(def), actor).update();
        audit.record(tenant, actor, "agent.save", def.name() + "@" + def.version(), Json.object().put("kind", def.kind()));
        return new Saved(def.name(), def.version(), def.kind());
    }

    public Optional<AgentDefinition> find(String tenant, String name, String version) {
        String sql = "select spec_json from agents where tenant_id = ? and name = ?" + (version == null ? "" : " and version = ?")
                + " order by created_at desc limit 1";
        var spec = jdbc.sql(sql).param(tenant).param(name);
        if (version != null) spec = spec.param(version);
        return spec.query(String.class).optional().map(s -> Json.MAPPER.readValue(s, AgentDefinition.class));
    }

    public List<Map<String, Object>> list(String tenant) {
        return jdbc.sql("select name, version, kind, created_by, created_at from agents where tenant_id = ? order by name, created_at desc")
                .param(tenant).query().listOfRows();
    }

    // ---- knowledge bases ----------------------------------------------------------------------------

    public Map<String, Object> putKnowledgeBase(String tenant, String actor, String name, String folder, Set<String> access) throws IOException {
        if (name == null || !name.matches("[a-z][a-z0-9-]{1,60}")) throw new IllegalArgumentException("knowledge base name must be lowercase letters, digits and '-'");
        var dir = workspace.resolve(folder);
        if (!java.nio.file.Files.isDirectory(dir)) throw new IllegalArgumentException("folder must be a directory inside the workspace");
        var kb = new KnowledgeBase(name, new Chunker(1200), new HashingEmbedder(512));
        int docs = kb.ingest(new FolderSource(dir, access == null ? Set.of() : access));
        jdbc.sql("delete from knowledge_bases where tenant_id = ? and name = ?").params(tenant, name).update();
        jdbc.sql("insert into knowledge_bases (tenant_id, name, folder, access_json) values (?, ?, ?, ?)")
                .params(tenant, name, folder, Json.write(access == null ? Set.of() : access)).update();
        kbs.put(tenant + "/" + name, kb);
        audit.record(tenant, actor, "kb.put", name, Json.object().put("documents", docs).put("chunks", kb.size()));
        return Map.of("name", name, "documents", docs, "chunks", kb.size());
    }

    KnowledgeBase knowledgeBase(String tenant, String name) {
        if (name == null) return null;
        return kbs.computeIfAbsent(tenant + "/" + name, k -> jdbc.sql("select folder, access_json from knowledge_bases where tenant_id = ? and name = ?")
                .params(tenant, name).query().listOfRows().stream().findFirst().map(row -> {
                    try {
                        var kb = new KnowledgeBase(name, new Chunker(1200), new HashingEmbedder(512));
                        Set<String> access = Json.MAPPER.readValue((String) row.get("access_json"), Set.class);
                        kb.ingest(new FolderSource(workspace.resolve((String) row.get("folder")), access));
                        return kb;
                    } catch (IOException e) {
                        throw new IllegalStateException("could not load knowledge base " + name);
                    }
                }).orElse(null));
    }

    // ---- API mode -----------------------------------------------------------------------------------

    public ApiAgent.Result invoke(String tenant, String actor, String name, String version, ApiAgent.Request req) {
        AgentDefinition def = find(tenant, name, version).orElseThrow(() -> new IllegalArgumentException("no agent " + name));
        if (!AgentDefinition.API.equals(def.kind())) throw new IllegalArgumentException(name + " is not an API-mode agent");
        metering.check(tenant, 1);
        var agent = new ApiAgent(def.api(), router, kb -> knowledgeBase(tenant, kb), sanitizer);
        var res = agent.invoke(req);
        metering.recordAgentCall(tenant, res.trace().usage());
        traces.save(tenant, "agent-" + name, res.trace().caseId(), res.trace(), null);
        return res;
    }

    // ---- agentic runs -------------------------------------------------------------------------------

    AgenticAgent agentic(String tenant, AgentDefinition def, Set<String> groups) {
        List<ToolPolicy> policies = new ArrayList<>();
        def.tools().forEach(t -> policies.add(t.policy()));
        KnowledgeBase kb = def.knowledgeBase() == null ? null : knowledgeBase(tenant, def.knowledgeBase().knowledgeBase());
        if (def.knowledgeBase() != null && kb == null) throw new IllegalArgumentException("knowledge base " + def.knowledgeBase().knowledgeBase() + " is not set up");
        if (kb != null) policies.add(KbTool.policy(8));
        return new AgenticAgent(def.agent(), router, () -> {
            var box = new GuardedToolbox(new ToolGuard(policies), new UntrustedContent(), ApprovalHandler.DENY_ALL, SecretRedactor.global(), null);
            def.tools().forEach(t -> box.register(t.name(), t.impl()));
            if (kb != null) {
                box.register(KbTool.NAME, KbTool.impl(kb, def.knowledgeBase().topKOrDefault(), def.knowledgeBase().modeOrDefault(), groups));
            }
            return box;
        }, sanitizer);
    }

    /** Runs synchronously (used by evals). */
    public AgenticAgent.Run runNow(String tenant, String name, String version, String task) {
        AgentDefinition def = find(tenant, name, version).orElseThrow(() -> new IllegalArgumentException("no agent " + name));
        if (!AgentDefinition.AGENTIC.equals(def.kind())) throw new IllegalArgumentException(name + " is not an agentic agent");
        metering.check(tenant, 1);
        var run = agentic(tenant, def, Set.of()).run(task, new Cancellation());
        metering.recordAgentCall(tenant, run.trace().usage());
        return run;
    }

    public String start(String tenant, String actor, String name, String version, String task, Set<String> groups) {
        AgentDefinition def = find(tenant, name, version).orElseThrow(() -> new IllegalArgumentException("no agent " + name));
        if (!AgentDefinition.AGENTIC.equals(def.kind())) throw new IllegalArgumentException(name + " is not an agentic agent");
        metering.check(tenant, 1);
        AgenticAgent agent = agentic(tenant, def, groups);
        String id = "ar_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        jdbc.sql("insert into agent_runs (id, tenant_id, agent, status, created_by) values (?, ?, ?, 'running', ?)")
                .params(id, tenant, def.name() + "@" + def.version(), actor).update();
        Cancellation c = new Cancellation();
        running.put(id, c);
        audit.record(tenant, actor, "agent.run", def.name() + "@" + def.version(), Json.object().put("run", id));
        Thread.ofVirtual().name("agent-" + id).start(() -> {
            String status = "failed", answer = null, traceId = null;
            try {
                var run = agent.run(task, c);
                status = run.status();
                answer = run.answer();
                metering.recordAgentCall(tenant, run.trace().usage());
                traceId = traces.save(tenant, "agent-" + name, id, run.trace(), null);
            } catch (RuntimeException e) {
                answer = SecretRedactor.global().redact(String.valueOf(e.getMessage()));
            } finally {
                running.remove(id);
                jdbc.sql("update agent_runs set status = ?, answer = ?, trace_id = ?, finished_at = ? where id = ?")
                        .params(status, answer, traceId, Timestamp.from(Instant.now()), id).update();
            }
        });
        return id;
    }

    public Optional<RunState> run(String tenant, String id) {
        return jdbc.sql("select id, agent, status, answer, trace_id, created_at, finished_at from agent_runs where tenant_id = ? and id = ?")
                .params(tenant, id).query(RunState.class).optional();
    }

    public boolean cancel(String tenant, String actor, String id) {
        if (run(tenant, id).isEmpty()) return false;
        Cancellation c = running.get(id);
        if (c != null) {
            c.cancel();
            audit.record(tenant, actor, "agent.cancel", id, null);
        }
        return c != null;
    }
}
