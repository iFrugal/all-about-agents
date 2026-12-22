package com.lazydevs.agents.server.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.EvalRunStore;
import com.lazydevs.agents.api.store.EvalRunStore.EvalRun;
import com.lazydevs.agents.api.store.EvalRunStore.Status;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.tenancy.PlatformAudit;

/**
 * Eval runs started through the API, kept in the database with a checkpoint of every finished case trial. A run that
 * stops part way, because the server restarted or the run failed, can be resumed: the checkpointed trials are kept
 * and only the rest run. A run is resumable when it failed, or when it is marked running but has sent no heartbeat
 * for {@code agents.runs.stale-after}. Each execution holds the run under its own token, so an execution that was
 * taken over cannot write any more.
 */
@Service
public class EvalRuns {

    private static final Logger log = LoggerFactory.getLogger(EvalRuns.class);

    /** What callers see: {@code status} is running, done, failed or interrupted (running, but no heartbeat for too long). */
    public record View(EvalRun run, String status, boolean resumable) {}

    /** The suite changed, the run is finished, or someone else is running it. */
    public static final class NotResumable extends RuntimeException {
        public NotResumable(String message) {
            super(message);
        }
    }

    private final EvalRunStore store;
    private final EvalService eval;
    private final Workspace workspace;
    private final PlatformAudit audit;
    private final Duration staleAfter;
    private final Duration heartbeat;
    private final ScheduledExecutorService beats = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("eval-run-heartbeat").factory());

    public EvalRuns(EvalRunStore store, EvalService eval, Workspace workspace, PlatformAudit audit,
                    @Value("${agents.runs.stale-after:PT5M}") Duration staleAfter, @Value("${agents.runs.heartbeat:PT30S}") Duration heartbeat) {
        this.store = store;
        this.eval = eval;
        this.workspace = workspace;
        this.audit = audit;
        this.staleAfter = staleAfter;
        this.heartbeat = heartbeat;
    }

    @PreDestroy
    void stop() {
        beats.shutdownNow();
    }

    /** Starts a run of the config at {@code configPath} and returns at once. */
    public View start(String tenant, String actor, String configPath) throws java.io.IOException {
        var p = eval.prepare(workspace.resolve(configPath));
        String id = "er_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String owner = newOwner();
        Timestamp now = new Timestamp(System.currentTimeMillis());
        int total = p.dataset().cases().size() * p.loaded().config().trialsOrDefault();
        store.create(new EvalRun(id, tenant, configPath, p.loaded().configHash(), p.dataset().hash(), Status.RUNNING, 0, total, null, null, null, null,
                actor, owner, now, now));
        audit.record(tenant, actor, "run.start", configPath, Json.object().put("run", id));
        launch(tenant, id, owner, p, List.of(), now.toInstant());
        return view(store.find(tenant, id).orElseThrow());
    }

    /** Resumes a run that stopped part way: its finished case trials are kept, the rest run now. */
    public View resume(String tenant, String actor, String id) throws java.io.IOException {
        EvalRun run = store.find(tenant, id).orElseThrow(() -> new java.util.NoSuchElementException(id));
        View v = view(run);
        if (!v.resumable()) {
            throw new NotResumable(run.status() == Status.DONE ? "this run has finished" : "this run is still running; it can be resumed once it stops sending heartbeats");
        }
        var p = eval.prepare(workspace.resolve(run.configPath()));
        if (!p.loaded().configHash().equals(run.configHash()) || !p.dataset().hash().equals(run.datasetHash())) {
            throw new NotResumable("the suite or its dataset changed since this run started; start a new run instead");
        }
        String owner = newOwner();
        Timestamp now = new Timestamp(System.currentTimeMillis());
        if (!store.claim(tenant, id, owner, Timestamp.from(now.toInstant().minus(staleAfter)), now)) {
            throw new NotResumable("someone else resumed this run first");
        }
        List<CaseResult> prior = store.cases(tenant, id);
        audit.record(tenant, actor, "run.resume", run.configPath(), Json.object().put("run", id).put("kept", prior.size()));
        launch(tenant, id, owner, p, prior, run.startedAt().toInstant());
        return view(store.find(tenant, id).orElseThrow());
    }

    public Optional<View> find(String tenant, String id) {
        return store.find(tenant, id).map(this::view);
    }

    public List<View> list(String tenant, int limit) {
        return store.list(tenant, limit).stream().map(this::view).toList();
    }

    View view(EvalRun r) {
        boolean stale = r.status() == Status.RUNNING && r.heartbeatAt().toInstant().isBefore(Instant.now().minus(staleAfter));
        String status = stale ? "interrupted" : r.status().value();
        return new View(r, status, stale || r.status() == Status.FAILED);
    }

    private void launch(String tenant, String id, String owner, EvalService.Prepared p, List<CaseResult> prior, Instant started) {
        AtomicInteger done = new AtomicInteger(prior.size());
        var beat = beats.scheduleAtFixedRate(() -> {
            try {
                store.progress(tenant, id, owner, done.get(), new Timestamp(System.currentTimeMillis()));
            } catch (RuntimeException e) {
                log.warn("eval run {} heartbeat failed: {}", id, e.getMessage());
            }
        }, heartbeat.toMillis(), heartbeat.toMillis(), TimeUnit.MILLISECONDS);
        Thread.ofVirtual().name("eval-run-" + id).start(() -> {
            try {
                EvalService.Executed e = eval.execute(tenant, p, (n, total, result) -> {
                    if (!store.saveCase(tenant, id, owner, result) && !held(tenant, id, owner)) {
                        throw new IllegalStateException("eval run " + id + " was taken over by another execution");
                    }
                    done.set(n);
                    store.progress(tenant, id, owner, n, new Timestamp(System.currentTimeMillis()));
                }, prior, started);
                // Save the experiment only while this execution still holds the run.
                if (held(tenant, id, owner)) {
                    eval.save(tenant, e);
                    ExperimentResult r = e.result();
                    store.finish(tenant, id, owner, Status.DONE, r.id(), r.summary().passRate(), r.summary().scorerErrorCount(), null, new Timestamp(System.currentTimeMillis()));
                }
            } catch (RuntimeException e) {
                String msg = SecretRedactor.global().redact(String.valueOf(e.getMessage()));
                if (!store.finish(tenant, id, owner, Status.FAILED, null, null, null, msg, new Timestamp(System.currentTimeMillis()))) {
                    log.info("eval run {}: an execution that was taken over stopped: {}", id, msg);
                }
            } finally {
                beat.cancel(false);
            }
        });
    }

    private boolean held(String tenant, String id, String owner) {
        return store.find(tenant, id).map(r -> r.owner().equals(owner) && r.status() == Status.RUNNING).orElse(false);
    }

    private static String newOwner() {
        return ProcessHandle.current().pid() + "-" + UUID.randomUUID().toString().substring(0, 12);
    }
}
