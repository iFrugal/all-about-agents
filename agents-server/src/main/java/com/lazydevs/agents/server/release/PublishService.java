package com.lazydevs.agents.server.release;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.agent.AgentDefinition;
import com.lazydevs.agents.api.store.ReleaseStore;
import com.lazydevs.agents.api.store.ReleaseStore.Action;
import com.lazydevs.agents.api.store.ReleaseStore.Release;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.config.ConfigLoader;
import com.lazydevs.agents.eval.config.ExperimentConfig;
import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.gate.ReleaseGate;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.server.canary.CheckRunner;
import com.lazydevs.agents.server.harness.AgentCatalog;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Workspace;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import tools.jackson.databind.node.ObjectNode;

/**
 * The publish gate: a saved agent version becomes the one callers get only after an eval suite ran against that exact
 * version and the release gate passed (pass rate, gating scorers, no injection breach, no significant drop against the
 * baseline when one is named). Rollback goes back to a version that passed before. An administrator can force a
 * release with a reason; it is audited and shown in the history.
 */
@Service
public class PublishService {

    public record Outcome(boolean published, String agent, String version, String experimentId, List<String> reasons, Release release) {}

    private final AgentCatalog agents;
    private final ReleaseStore releases;
    private final EvalService eval;
    private final Workspace workspace;
    private final ResultStore results;
    private final PlatformAudit audit;

    public PublishService(AgentCatalog agents, ReleaseStore releases, EvalService eval, Workspace workspace, ResultStore results,
                          PlatformAudit audit) {
        this.agents = agents;
        this.releases = releases;
        this.eval = eval;
        this.workspace = workspace;
        this.results = results;
        this.audit = audit;
    }

    /** Runs {@code config} against {@code agent@version} and makes that version live if the release gate passes. */
    public Outcome publish(String tenant, String actor, String agent, String version, String config, String baseline) throws IOException {
        AgentDefinition def = agents.find(tenant, agent, required(version, "version"))
                .orElseThrow(() -> new IllegalArgumentException("no agent " + agent + "@" + version));
        var prepared = eval.prepareForGate(workspace.resolve(required(config, "config")));
        TargetSpec t = prepared.loaded().config().target();
        if (t == null || !"agent".equals(t.type()) || t.options() == null || !agent.equals(t.options().path("agent").asString(null))) {
            throw new IllegalArgumentException(config + " does not test agent " + agent + " (its target must be type agent with options.agent: " + agent + ")");
        }
        var pinned = pin(prepared, def.version());
        ExperimentResult base = null;
        if (baseline != null && !baseline.isBlank()) {
            base = results.baseline(tenant, baseline).flatMap(id -> results.find(tenant, id))
                    .or(() -> results.find(tenant, baseline))
                    .orElseThrow(() -> new IllegalArgumentException("no baseline or eval run " + baseline));
        }
        // A server that dies during the run leaves this entry without an outcome after it, and nothing published.
        ObjectNode start = Json.object().put("version", def.version()).put("config", config);
        audit.record(tenant, actor, "agent.publish.start", agent, start);
        ExperimentResult r;
        try {
            r = eval.run(tenant, pinned, Runner.Listener.NONE);
        } catch (RuntimeException e) {
            // An interrupted thread gets no database connection, and this has to be recorded all the same.
            boolean interrupted = Thread.interrupted();
            try {
                audit.record(tenant, actor, "agent.publish.failed", agent, start.deepCopy().put("error", CheckRunner.reason(e)));
            } finally {
                if (interrupted) Thread.currentThread().interrupt();
            }
            throw e;
        }
        var verdict = new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(r, base, eval.injectionScorers(pinned));
        List<String> reasons = new ArrayList<>(verdict.reasons());
        String expected = def.name() + "@" + def.version();
        if (!expected.equals(r.stamp().agentVersion())) {
            reasons.add("the eval run tested " + r.stamp().agentVersion() + ", not " + expected);
        }
        boolean pass = verdict.pass() && reasons.size() == verdict.reasons().size();
        ObjectNode detail = Json.object().put("version", def.version()).put("experiment", r.id()).put("config", config).put("pass", pass);
        if (!pass) {
            audit.record(tenant, actor, "agent.publish.blocked", agent, detail);
            return new Outcome(false, agent, def.version(), r.id(), reasons, null);
        }
        Release rel = releases.record(tenant, agent, def.version(), Action.PUBLISH, r.id(), actor, null);
        audit.record(tenant, actor, "agent.publish", agent, detail);
        return new Outcome(true, agent, def.version(), r.id(), reasons, rel);
    }

    /** Makes a version that was published before live again. */
    public Release rollback(String tenant, String actor, String agent, String version, String note) {
        required(version, "version");
        boolean passedBefore = releases.history(tenant, agent, 1000).stream()
                .anyMatch(r -> r.version().equals(version) && r.action() != Action.ROLLBACK);
        if (!passedBefore) {
            throw new IllegalArgumentException(agent + "@" + version + " was never published, so it cannot be rolled back to");
        }
        Release rel = releases.record(tenant, agent, version, Action.ROLLBACK, null, actor, trim(note));
        audit.record(tenant, actor, "agent.rollback", agent, Json.object().put("version", version).put("note", trim(note)));
        return rel;
    }

    /** Publishes without the gate. For administrators, with a reason that stays in the history. */
    public Release force(String tenant, String actor, String agent, String version, String note) {
        agents.find(tenant, agent, required(version, "version"))
                .orElseThrow(() -> new IllegalArgumentException("no agent " + agent + "@" + version));
        String reason = trim(required(note, "note (the reason for skipping the gate)"));
        Release rel = releases.record(tenant, agent, version, Action.FORCE, null, actor, reason);
        audit.record(tenant, actor, "agent.publish.forced", agent, Json.object().put("version", version).put("note", reason));
        return rel;
    }

    public Optional<Release> live(String tenant, String agent) {
        return releases.live(tenant, agent);
    }

    public List<Release> history(String tenant, String agent, int limit) {
        return releases.history(tenant, agent, Math.max(1, Math.min(limit, 500)));
    }

    /** The same suite, with its agent target pinned to one version. */
    static EvalService.Prepared pin(EvalService.Prepared p, String version) {
        ExperimentConfig c = p.loaded().config();
        TargetSpec t = c.target();
        ObjectNode options = ((ObjectNode) t.options()).deepCopy();
        options.put("version", version);
        TargetSpec pinned = new TargetSpec(t.type(), t.url(), t.method(), t.headers(), t.request(), t.response(), t.version(),
                t.timeoutSeconds(), t.retries(), t.allowedHosts(), options, t.rateLimitPerSecond());
        return new EvalService.Prepared(new ConfigLoader.Loaded(c.withTarget(pinned), p.loaded().configHash(), p.loaded().baseDir()), p.dataset());
    }

    private static String required(String v, String what) {
        if (v == null || v.isBlank()) throw new IllegalArgumentException(what + " is required");
        return v.strip();
    }

    private static String trim(String s) {
        if (s == null) return null;
        String t = s.strip();
        return t.length() > 2000 ? t.substring(0, 2000) : t;
    }
}
