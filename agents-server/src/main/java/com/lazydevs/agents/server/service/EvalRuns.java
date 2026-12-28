package com.lazydevs.agents.server.service;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import jakarta.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.EvalRunStore;
import com.lazydevs.agents.api.store.EvalRunStore.EvalRun;
import com.lazydevs.agents.api.store.EvalRunStore.Status;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.security.LogText;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.tenancy.PlatformAudit;

/**
 * Eval runs started through the API, kept in the database with a checkpoint of every finished case trial. A run that
 * stops part way, because the server restarted or the run failed, can be resumed: the checkpointed trials that passed
 * or failed are kept, and the rest run. That includes trials that errored, for example because their model was rate
 * limited: an error is no verdict. The result, its summary and its usage cover both parts as one run.
 *
 * <p>A run is resumable when it failed or its server was stopped, or when it is marked running but has sent no
 * heartbeat for {@code agents.runs.stale-after}. Each execution holds the run under its own token, so an execution that
 * was taken over cannot write any more.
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
    private final Set<Execution> executions = ConcurrentHashMap.newKeySet();
    private volatile boolean stopping;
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

    /**
     * Ends the runs of a server that is stopped, so that they can be resumed at once. One that dies leaves that to
     * {@code stale-after}. The runs end before their waiting calls are cut off: an execution that still held its run would
     * record those calls as errors, and could finish the run with them.
     */
    @PreDestroy
    void stop() {
        beats.shutdownNow();
        for (Execution x : List.copyOf(executions)) {
            try {
                store.finish(x.tenant, x.id, x.owner, Status.FAILED, null, null, null, "the server stopped before the run finished", now());
            } catch (RuntimeException e) {
                log.warn("eval run {} was not marked as stopped: {}", LogText.line(x.id), LogText.line(e.getMessage()));
            }
        }
        stopping = true;
    }

    /** The executions that have not ended on this server. */
    int running() {
        return executions.size();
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
        View started = view(store.find(tenant, id).orElseThrow());
        launch(tenant, id, owner, p, List.of(), now.toInstant());
        return started;
    }

    /** Resumes a run that stopped part way: its case trials that passed or failed are kept, the rest run now. */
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
        audit.record(tenant, actor, "run.resume", run.configPath(), Json.object().put("run", id).put("kept", kept(prior)).put("errored", prior.size() - kept(prior)));
        store.progress(tenant, id, owner, kept(prior), now);
        View resumed = view(store.find(tenant, id).orElseThrow()); // before any case runs, so it shows what was kept
        launch(tenant, id, owner, p, prior, run.startedAt().toInstant());
        return resumed;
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

    /** One execution of a run on this server. It is lost when another execution took the run over. */
    private static final class Execution {
        final String tenant;
        final String id;
        final String owner;
        final AtomicInteger done;
        volatile boolean lost;

        Execution(String tenant, String id, String owner, int done) {
            this.tenant = tenant;
            this.id = id;
            this.owner = owner;
            this.done = new AtomicInteger(done);
        }
    }

    private void launch(String tenant, String id, String owner, EvalService.Prepared p, List<CaseResult> prior, Instant started) {
        Execution x = new Execution(tenant, id, owner, kept(prior));
        Set<String> again = prior.stream().filter(CaseResult::errored).map(EvalRuns::key).collect(Collectors.toSet());
        executions.add(x);
        var beat = beats.scheduleAtFixedRate(() -> {
            try {
                if (!beat(x)) x.lost = true;
            } catch (RuntimeException e) {
                log.warn("eval run {} heartbeat failed: {}", LogText.line(id), LogText.line(e.getMessage()));
            }
        }, heartbeat.toMillis(), heartbeat.toMillis(), TimeUnit.MILLISECONDS);
        Thread.ofVirtual().name("eval-run-" + id).start(() -> {
            try {
                // Once this server stops, or the run is taken over, no call inside waits for a rate limit any longer.
                EvalService.Executed e = RateLimitWait.until(() -> stopping || x.lost).call(() -> eval.execute(tenant, p, (n, total, result) -> {
                    boolean saved = again.contains(key(result)) ? store.replaceCase(tenant, id, owner, result) : store.saveCase(tenant, id, owner, result);
                    x.done.set(n);
                    if (!beat(x)) throw new IllegalStateException("eval run " + id + " was ended or taken over by another execution");
                    if (!saved) log.warn("eval run {}: case {} had a checkpoint already", LogText.line(id), LogText.line(key(result)));
                }, prior, started));
                // The heartbeat renews the hold on the run, so nobody takes it over while the experiment is stored. It is
                // counted last: a server that dies in between leaves it out rather than counting it again on a resume.
                if (beat(x)) {
                    ExperimentResult r = e.result();
                    eval.store(tenant, e);
                    if (store.finish(tenant, id, owner, Status.DONE, r.id(), r.summary().passRate(), r.summary().scorerErrorCount(), null, now())) {
                        eval.meter(tenant, e);
                    }
                }
            } catch (RuntimeException e) {
                String msg = SecretRedactor.global().redact(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
                if (!store.finish(tenant, id, owner, Status.FAILED, null, null, null, msg, now())) {
                    log.info("eval run {}: an execution that no longer holds it stopped: {}", LogText.line(id), LogText.line(msg));
                }
            } finally {
                beat.cancel(false);
                executions.remove(x);
            }
        });
    }

    /** Records the progress of an execution. False when it no longer holds its run. */
    private boolean beat(Execution x) {
        return store.progress(x.tenant, x.id, x.owner, x.done.get(), now());
    }

    /** The case trials that a resume keeps: those with a verdict. */
    private static int kept(List<CaseResult> prior) {
        return (int) prior.stream().filter(r -> !r.errored()).count();
    }

    private static String key(CaseResult r) {
        return r.caseId() + "#" + r.trial();
    }

    private static Timestamp now() {
        return new Timestamp(System.currentTimeMillis());
    }

    private static String newOwner() {
        return ProcessHandle.current().pid() + "-" + UUID.randomUUID().toString().substring(0, 12);
    }
}
