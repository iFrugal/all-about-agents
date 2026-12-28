package com.lazydevs.agents.server.api;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import io.swagger.v3.oas.annotations.Hidden;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.lazydevs.agents.server.canary.AlertSink;
import com.lazydevs.agents.server.canary.CanaryService;
import com.lazydevs.agents.server.canary.CheckRunner;
import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.server.platform.Retention;
import com.lazydevs.agents.server.review.ReviewService;
import com.lazydevs.agents.server.service.ConfigCatalog;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Promoter;
import com.lazydevs.agents.server.service.Workspace;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.server.tenancy.ApiKeyService;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;
import com.lazydevs.agents.eval.drift.Attribution;
import com.lazydevs.agents.eval.drift.DependencyDrift;
import com.lazydevs.agents.eval.drift.DriftDetector;
import com.lazydevs.agents.eval.drift.RunComparison;
import com.lazydevs.agents.eval.gate.ReleaseGate;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.Summary;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.VersionStamp;
import com.lazydevs.agents.eval.otel.OtelTraceMapper;
import com.lazydevs.agents.eval.report.ReliabilityReport;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.eval.security.SecretRedactor;
import jakarta.servlet.http.HttpServletRequest;
import tools.jackson.databind.JsonNode;

/** REST API v1. Every handler resolves the caller's tenant and checks their role first. */
@RestController
@RequestMapping("/api/v1")
public class ApiController {

    private final EvalService eval;
    private final ResultStore store;
    private final TraceStore traces;
    private final CanaryService canaries;
    private final Workspace workspace;
    private final ApiKeyService keys;
    private final PlatformAudit audit;
    private final com.lazydevs.agents.server.service.EvalRuns evalRuns;
    private final ReviewService reviews;
    private final Promoter promoter;
    private final ConfigCatalog configs;
    private final Metering metering;
    private final Retention retention;

    public ApiController(EvalService eval, ResultStore store, TraceStore traces, CanaryService canaries, Workspace workspace,
                         ApiKeyService keys, PlatformAudit audit, ReviewService reviews, Promoter promoter, ConfigCatalog configs,
                         Metering metering, Retention retention, com.lazydevs.agents.server.service.EvalRuns evalRuns) {
        this.evalRuns = evalRuns;
        this.configs = configs;
        this.metering = metering;
        this.retention = retention;
        this.reviews = reviews;
        this.promoter = promoter;
        this.eval = eval;
        this.store = store;
        this.traces = traces;
        this.canaries = canaries;
        this.workspace = workspace;
        this.keys = keys;
        this.audit = audit;
    }

    public record ExperimentDetail(String id, String name, Instant startedAt, Instant finishedAt, int trials, double passThreshold,
                                   double experimentThreshold, boolean passed, Summary summary, VersionStamp stamp) {}

    // ---- experiments -------------------------------------------------------------------------------

    @Operation(summary = "List eval runs, newest first")
    @GetMapping("/experiments")
    public List<ResultStore.ExperimentRow> listExperiments(HttpServletRequest req, @RequestParam(required = false) String name,
                                                       @RequestParam(defaultValue = "50") int limit) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return store.list(p.tenant(), name, Math.min(limit, 500));
    }

    @Operation(summary = "Get one eval run with its summary and version stamp")
    @GetMapping("/experiments/{id}")
    public ExperimentDetail getExperiment(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        ExperimentResult r = find(p, id);
        return new ExperimentDetail(r.id(), r.name(), r.startedAt(), r.finishedAt(), r.trials(), r.passThreshold(), r.experimentThreshold(),
                r.passed(), r.summary(), r.stamp());
    }

    @Operation(summary = "Get the case results of an eval run, with scores and traces")
    @GetMapping("/experiments/{id}/results")
    public List<CaseResult> listResults(HttpServletRequest req, @PathVariable String id,
                                    @RequestParam(defaultValue = "false") boolean failed, @RequestParam(required = false) String tag) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return find(p, id).results().stream().filter(c -> (!failed || !c.passed()) && (tag == null || c.tags().contains(tag))).toList();
    }

    @Operation(summary = "Group the failed cases of an eval run by how and why they failed, largest group first")
    @GetMapping("/experiments/{id}/clusters")
    public List<com.lazydevs.agents.eval.analysis.FailureClusters.Cluster> failureClusters(HttpServletRequest req, @PathVariable String id,
                                                                                           @RequestParam(defaultValue = "0.5") double similarity) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return new com.lazydevs.agents.eval.analysis.FailureClusters(similarity).of(find(p, id).results());
    }

    @Operation(summary = "Download a self-contained HTML reliability report")
    @GetMapping(value = "/experiments/{id}/report", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> getReport(HttpServletRequest req, @PathVariable String id, @RequestParam(required = false) String baseline) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        ExperimentResult r = find(p, id);
        DriftDetector.Report drift = baseline == null ? null : new DriftDetector(DriftDetector.Settings.DEFAULT).compare(find(p, baseline), r);
        return ResponseEntity.ok()
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'")
                .contentType(MediaType.TEXT_HTML)
                .body(ReliabilityReport.html(r, drift, null));
    }

    @Operation(summary = "Compare two eval runs and say whose change caused the difference")
    @GetMapping("/compare")
    public Comparison compare(HttpServletRequest req, @RequestParam String baseline, @RequestParam String current) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        DriftDetector.Report rep = new DriftDetector(DriftDetector.Settings.DEFAULT).compare(find(p, baseline), find(p, current));
        return new Comparison(rep.headline(), rep.verdict(), rep.alert(), rep.baselineErrors(), rep.currentErrors(), rep.attribution(),
                rep.comparison().regressions(), rep.comparison().improvements(), rep.comparison().errored(),
                rep.scorerDeltas(), DependencyDrift.compare(find(p, baseline), find(p, current)));
    }

    /** {@code alert} is true only for a drop. Case runs that errored are counted per side and left out of the comparison. */
    public record Comparison(String headline, DriftDetector.Verdict verdict, boolean alert, int baselineErrors, int currentErrors,
                             Attribution.Result attribution, List<RunComparison.CaseDelta> regressed,
                             List<RunComparison.CaseDelta> improved, List<RunComparison.CaseDelta> errored, Map<String, Double> scorerDeltas,
                             List<DependencyDrift.ToolChange> dependencyDrift) {}

    // ---- runs and the gate --------------------------------------------------------------------------

    /** {@code config} is a path inside the workspace. */
    public record EvalRunRequest(String config, String baseline) {}

    /**
     * An eval run started through the API. {@code status}: running, done, failed, or interrupted (it stopped sending
     * heartbeats, for example because the server restarted). A {@code resumable} run keeps the cases that passed or failed.
     * {@code done} counts finished cases, with those that errored.
     * {@code scorerErrors} is how many times a scorer failed in the finished run.
     */
    public record RunJob(String id, String status, String tenant, String config, String experimentId, Double passRate, Integer scorerErrors,
                         String error, int done, int total, boolean resumable, String startedAt) {
        static RunJob of(com.lazydevs.agents.server.service.EvalRuns.View v) {
            var r = v.run();
            return new RunJob(r.id(), v.status(), r.tenant(), r.configPath(), r.experimentId(), r.passRate(), r.scorerErrors(), r.error(),
                    r.done(), r.total(), v.resumable(), r.startedAt().toInstant().toString());
        }
    }

    public record GateVerdict(boolean pass, String experimentId, List<String> reasons) {}

    @Operation(summary = "Start an eval run from a config in the workspace")
    @ApiResponse(responseCode = "202", description = "Started. Poll the run for its result")
    @PostMapping("/runs")
    public ResponseEntity<RunJob> startEvalRun(HttpServletRequest req, @RequestBody EvalRunRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        RunJob job = RunJob.of(evalRuns.start(p.tenant(), p.actor(), body.config()));
        return ResponseEntity.status(HttpStatus.ACCEPTED).header(HttpHeaders.LOCATION, "/api/v1/runs/" + job.id()).body(job);
    }

    @Operation(summary = "Get the progress of an eval run started through the API")
    @GetMapping("/runs/{jobId}")
    public RunJob getEvalRun(HttpServletRequest req, @PathVariable String jobId) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return evalRuns.find(p.tenant(), jobId).map(RunJob::of).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Operation(summary = "List eval runs started through the API, newest first, with any that stopped part way")
    @GetMapping("/runs")
    public List<RunJob> listEvalRuns(HttpServletRequest req, @RequestParam(defaultValue = "20") int limit) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return evalRuns.list(p.tenant(), Math.clamp(limit, 1, 200)).stream().map(RunJob::of).toList();
    }

    @Operation(summary = "Resume an eval run that stopped part way. Cases that passed or failed are kept; the rest run now, with those that errored")
    @ApiResponse(responseCode = "202", description = "Resumed. Poll the run for its result")
    @ApiResponse(responseCode = "409", description = "Not resumable: finished, still running, or the suite changed")
    @PostMapping("/runs/{jobId}/resume")
    public ResponseEntity<RunJob> resumeEvalRun(HttpServletRequest req, @PathVariable String jobId) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        if (evalRuns.find(p.tenant(), jobId).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        RunJob job = RunJob.of(evalRuns.resume(p.tenant(), p.actor(), jobId));
        return ResponseEntity.status(HttpStatus.ACCEPTED).header(HttpHeaders.LOCATION, "/api/v1/runs/" + job.id()).body(job);
    }

    @Operation(summary = "Run the release gate and wait for the verdict")
    @ApiResponse(responseCode = "200", description = "Ship: every check passed")
    @ApiResponse(responseCode = "409", description = "Blocked: see reasons", content = @Content(schema = @Schema(implementation = GateVerdict.class)))
    @PostMapping("/gate")
    public ResponseEntity<GateVerdict> runGate(HttpServletRequest req, @RequestBody EvalRunRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        ExperimentResult base = body.baseline() == null ? null : find(p, body.baseline());
        var prepared = eval.prepareForGate(workspace.resolve(body.config()));
        ExperimentResult r = eval.run(p.tenant(), prepared, Runner.Listener.NONE);
        var v = new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(r, base, eval.injectionScorers(prepared));
        audit.record(p.tenant(), p.actor(), "gate.evaluate", body.config(), Json.object().put("pass", v.pass()).put("experiment", r.id()));
        return ResponseEntity.status(v.pass() ? HttpStatus.OK : HttpStatus.CONFLICT).body(new GateVerdict(v.pass(), r.id(), v.reasons()));
    }

    // ---- baselines ----------------------------------------------------------------------------------

    @Operation(summary = "Pin a baseline to an eval run")
    @PutMapping("/baselines/{name}")
    public BaselineSet setBaseline(HttpServletRequest req, @PathVariable String name, @RequestBody BaselineRequest body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        String id = find(p, body.experimentId()).id();
        store.setBaseline(p.tenant(), name, id);
        audit.record(p.tenant(), p.actor(), "baseline.set", name, Json.object().put("experimentId", id));
        return new BaselineSet(name, id);
    }

    public record BaselineRequest(String experimentId) {}

    public record BaselineSet(String baseline, String experimentId) {}

    @Operation(summary = "List baselines")
    @GetMapping("/baselines")
    public List<ResultStore.BaselineRow> listBaselines(HttpServletRequest req) {
        return store.baselines(Principal.of(req).require(Role.VIEWER).tenant());
    }

    // ---- eval configs in the workspace --------------------------------------------------------------

    @Operation(summary = "List the eval configs in the workspace")
    @GetMapping("/configs")
    public List<ConfigCatalog.ConfigRow> listConfigs(HttpServletRequest req) throws java.io.IOException {
        Principal.of(req).require(Role.VIEWER);
        return configs.list();
    }

    // ---- traces (OpenTelemetry OTLP/HTTP JSON) ------------------------------------------------------

    /** Standard OTLP path, for exporters that only take a base URL. */
    @Hidden
    @PostMapping(value = "/otlp/v1/traces", consumes = MediaType.APPLICATION_JSON_VALUE)
    public IngestResult ingestOtlp(HttpServletRequest req, @RequestBody JsonNode otlp, @RequestParam(defaultValue = "otel") String source,
                                   @RequestParam(defaultValue = "1.0") double sampleRate) {
        return ingestTraces(req, otlp, source, sampleRate);
    }

    @Operation(summary = "Import OpenTelemetry traces (OTLP/HTTP JSON)")
    @PostMapping(value = "/traces", consumes = MediaType.APPLICATION_JSON_VALUE)
    public IngestResult ingestTraces(HttpServletRequest req, @RequestBody JsonNode otlp,
                                      @RequestParam(defaultValue = "otel") String source,
                                      @RequestParam(defaultValue = "1.0") double sampleRate) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        if (!source.matches("[a-z0-9_-]{1,32}")) {
            throw new IllegalArgumentException("source must be 1-32 lowercase letters, digits, '-' or '_'");
        }
        var mapped = new OtelTraceMapper().map(otlp);
        List<String> ids = mapped.stream().filter(m -> TraceStore.sampled(m.traceId(), sampleRate))
                .map(m -> traces.save(p.tenant(), source, m.traceId(), m.trace(), m.raw())).toList();
        return new IngestResult(mapped.size(), ids.size(), ids);
    }

    public record IngestResult(int received, int stored, List<String> ids) {}

    @Operation(summary = "Get one trace, by our id or by the id its sender gave it")
    @GetMapping("/traces/{id}")
    public Trace getTrace(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return traces.findAny(p.tenant(), id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Operation(summary = "List stored traces, newest first. inEval=false leaves out the calls that evals made, inEval=true shows only those")
    @GetMapping("/traces")
    public List<TraceStore.Row> listTraces(HttpServletRequest req, @RequestParam(required = false) String source,
                                           @RequestParam(required = false) Boolean inEval,
                                           @RequestParam(defaultValue = "50") int limit) {
        return traces.list(Principal.of(req).require(Role.VIEWER).tenant(), source, inEval, Math.min(limit, 500));
    }

    public record PromoteRequest(String dataset, String caseId, List<String> expect) {}

    @Operation(summary = "Turn a trace into a dataset case")
    @PostMapping("/traces/{id}/promote")
    public JsonNode promoteTrace(HttpServletRequest req, @PathVariable String id, @RequestBody PromoteRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return promoter.promote(p.tenant(), p.actor(), id, body.dataset(), body.caseId(),
                body.expect() == null ? List.of("end_state", "tool_calls") : body.expect());
    }

    // ---- human review and judge calibration ---------------------------------------------------------

    public record EnqueueRequest(String experimentId, String config, Double sampleRate, Double band) {}

    @Operation(summary = "Queue LLM judge verdicts for human review")
    @PostMapping("/reviews")
    public Enqueued enqueueReviews(HttpServletRequest req, @RequestBody EnqueueRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var prepared = eval.prepare(workspace.resolve(body.config()));
        String id = find(p, body.experimentId()).id();
        int n = reviews.enqueue(p.tenant(), p.actor(), id, prepared.loaded().config().scorers(), prepared.loaded().config().judgeOrDefault(),
                body.sampleRate() == null ? 0.2 : body.sampleRate(), body.band() == null ? 0.15 : body.band());
        return new Enqueued(n, id);
    }

    public record Enqueued(int queued, String experimentId) {}

    @Operation(summary = "List review items")
    @GetMapping("/reviews")
    public List<ReviewService.Item> listReviews(HttpServletRequest req, @RequestParam(defaultValue = "open") String status,
                                                @RequestParam(defaultValue = "50") int limit) {
        Principal p = Principal.of(req).require(Role.REVIEWER);
        return reviews.queue(p.tenant(), "all".equals(status) ? null : status, Math.min(limit, 500));
    }

    @Operation(summary = "Get a review item with the judge verdict and what the agent did")
    @GetMapping("/reviews/{id}")
    public ReviewService.Detail getReview(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.REVIEWER);
        return reviews.detail(p.tenant(), id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record LabelRequest(Boolean pass, String comment) {}

    @Operation(summary = "Record your verdict on a review item")
    @PutMapping("/reviews/{id}/label")
    public Labeled labelReview(HttpServletRequest req, @PathVariable String id, @RequestBody LabelRequest body) {
        Principal p = Principal.of(req).require(Role.REVIEWER);
        if (body.pass() == null) {
            throw new IllegalArgumentException("pass (true or false) is required");
        }
        reviews.label(p.tenant(), p.actor(), id, body.pass(), body.comment());
        return new Labeled(id, body.pass());
    }

    public record Labeled(String item, boolean pass) {}

    @Operation(summary = "List how well each LLM judge agrees with human labels, newest first")
    @GetMapping("/calibrations")
    public List<ReviewService.Calibration> listCalibrations(HttpServletRequest req) {
        return reviews.calibrations(Principal.of(req).require(Role.VIEWER).tenant());
    }

    public record CalibrateRequest(String config, String scorer, Boolean recheck) {}

    @Operation(summary = "Measure how well an LLM judge agrees with human labels")
    @PostMapping("/calibrations")
    public ReviewService.Calibration calibrate(HttpServletRequest req, @RequestBody CalibrateRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var prepared = eval.prepare(workspace.resolve(body.config()));
        var cfg = prepared.loaded().config();
        var spec = cfg.scorers().stream().filter(s -> s.effectiveName().equals(body.scorer())).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("no scorer named " + body.scorer()));
        return Boolean.TRUE.equals(body.recheck())
                ? reviews.recheck(p.tenant(), p.actor(), prepared, body.scorer(), eval.uncachedJudge())
                : reviews.calibrate(p.tenant(), p.actor(), ReviewService.judgeKey(spec, cfg.judgeOrDefault()));
    }

    // ---- canaries and alerts ------------------------------------------------------------------------

    @Operation(summary = "List scheduled canaries. Of a webhook, only the scheme and host are shown")
    @GetMapping("/schedules")
    public List<CanaryService.Schedule> listSchedules(HttpServletRequest req) {
        return canaries.list(Principal.of(req).require(Role.VIEWER).tenant());
    }

    @Operation(summary = "Create or replace a scheduled canary")
    @PutMapping("/schedules/{name}")
    public ScheduleSaved putSchedule(HttpServletRequest req, @PathVariable String name, @RequestBody ScheduleRequest s) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        if (s.configPath() == null || s.baseline() == null || s.cron() == null) {
            throw new IllegalArgumentException("configPath, baseline and cron are required");
        }
        boolean enabled = s.enabled() == null || s.enabled();
        canaries.upsert(p.tenant(), new CanaryService.Settings(name, s.configPath(), s.baseline(), s.cron(), s.webhookUrl(), enabled));
        // A webhook's URL is its credential, so the audit log only says that one was sent.
        audit.record(p.tenant(), p.actor(), "schedule.put", name, Json.object().put("configPath", s.configPath()).put("baseline", s.baseline())
                .put("cron", s.cron()).put("webhook", s.webhookUrl() != null && !s.webhookUrl().isBlank()).put("enabled", enabled));
        return new ScheduleSaved(name);
    }

    /** {@code cron} is a six-field Spring cron expression in UTC; {@code enabled} defaults to true. A {@code webhookUrl} that is
     * missing or masked, as GET /schedules returns it, keeps the stored one; an empty one removes it. */
    public record ScheduleRequest(String configPath, String baseline, String cron, String webhookUrl, Boolean enabled) {}

    public record ScheduleSaved(String schedule) {}

    /** {@code alert} is true only for a drop. */
    public record CanaryOutcome(String experimentId, DriftDetector.Verdict verdict, boolean alert, String headline, String attribution, String alertId, List<String> flipped) {}

    @Operation(summary = "Run a canary now and wait for the result")
    @PostMapping("/schedules/{name}/run")
    public CanaryOutcome runSchedule(HttpServletRequest req, @PathVariable String name) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var s = canaries.list(p.tenant()).stream().filter(x -> x.name().equals(name)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        audit.record(p.tenant(), p.actor(), "schedule.run", name, Json.object().put("configPath", s.configPath()).put("baseline", s.baseline()));
        var o = canaries.runNow(p.tenant(), name);
        return new CanaryOutcome(o.result().id(), o.report().verdict(), o.report().alert(), o.report().headline(), o.report().attribution().summary(), o.alertId(),
                o.report().comparison().regressions().stream().map(RunComparison.CaseDelta::caseId).toList());
    }

    @Operation(summary = "List drift alerts, newest first")
    @GetMapping("/alerts")
    public List<AlertSink.AlertRow> listAlerts(HttpServletRequest req, @RequestParam(defaultValue = "50") int limit) {
        return canaries.alerts(Principal.of(req).require(Role.VIEWER).tenant(), Math.min(limit, 500));
    }

    // ---- keys and audit (admin) ---------------------------------------------------------------------

    public record KeyRequest(String tenant, String name, Role role) {}

    @Operation(summary = "Create an API key. The key is returned once and never stored")
    @PostMapping("/keys")
    public ApiKeyService.Created createKey(HttpServletRequest req, @RequestBody KeyRequest body) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        // A tenant admin creates keys for their own tenant; only the bootstrap admin can create other tenants.
        String tenant = body.tenant() == null ? p.tenant() : body.tenant();
        if (!tenant.equals(p.tenant()) && !"bootstrap".equals(p.keyId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "cannot create keys for another tenant");
        }
        return keys.create(tenant, body.name(), body.role() == null ? Role.VIEWER : body.role(), p.actor());
    }

    @Operation(summary = "List API keys")
    @GetMapping("/keys")
    public List<ApiKeyService.KeyRow> listKeys(HttpServletRequest req) {
        return keys.list(Principal.of(req).require(Role.ADMIN).tenant());
    }

    @Operation(summary = "Revoke an API key")
    @DeleteMapping("/keys/{id}")
    public Revoked revokeKey(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        keys.revoke(p.tenant(), id, p.actor());
        return new Revoked(id);
    }

    public record Revoked(String revoked) {}

    /** {@code brokenAt} is the first entry whose hash does not match, or -1. */
    public record AuditTrail(boolean intact, long brokenAt, List<PlatformAudit.Entry> entries) {}

    @Operation(summary = "Get the audit trail and check that its hash chain is intact")
    @GetMapping("/audit")
    public AuditTrail getAudit(HttpServletRequest req, @RequestParam(defaultValue = "100") int limit) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        Long broken = audit.verify(p.tenant());
        return new AuditTrail(broken == null, broken == null ? -1 : broken, audit.recent(p.tenant(), Math.min(limit, 1000)));
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private ExperimentResult find(Principal p, String idOrBaseline) {
        return store.find(p.tenant(), idOrBaseline)
                .or(() -> store.baseline(p.tenant(), idOrBaseline).flatMap(x -> store.find(p.tenant(), x)))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @ExceptionHandler(com.lazydevs.agents.server.service.EvalRuns.NotResumable.class)
    public ResponseEntity<Map<String, String>> notResumable(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", String.valueOf(e.getMessage())));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }

    @ExceptionHandler(Metering.QuotaExceeded.class)
    public ResponseEntity<Map<String, String>> quota(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(CheckRunner.AlreadyRunning.class)
    public ResponseEntity<Map<String, String>> alreadyRunning(CheckRunner.AlreadyRunning e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(CheckRunner.CheckFailed.class)
    public ResponseEntity<Map<String, String>> checkFailed(CheckRunner.CheckFailed e) {
        return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
    }

    // ---- usage and retention ------------------------------------------------------------------------

    @Operation(summary = "Get daily usage and limits")
    @GetMapping("/usage")
    public UsageReport getUsage(HttpServletRequest req, @RequestParam(defaultValue = "30") int days) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return new UsageReport(metering.recent(p.tenant(), Math.min(days, 366)), metering.limits());
    }

    public record UsageReport(List<Metering.Day> days, Metering.Limits limits) {}

    public record RetentionReport(Retention.Settings settings, Retention.Plan wouldDelete) {}

    public record Me(String tenant, Role role, String name) {}

    @Operation(summary = "Get the retention settings and what a purge would delete")
    @GetMapping("/retention")
    public RetentionReport getRetention(HttpServletRequest req) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return new RetentionReport(retention.settings(), retention.plan(p.tenant(), java.time.Instant.now()));
    }

    @Operation(summary = "Delete data past its retention period")
    @PostMapping("/retention/purge")
    public Retention.Plan purgeRetention(HttpServletRequest req) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return retention.purge(p.tenant(), p.actor(), java.time.Instant.now());
    }

    @Operation(summary = "Get the caller: tenant, role and name")
    @GetMapping("/me")
    public Me getMe(HttpServletRequest req) {
        Principal p = Principal.of(req);
        return new Me(p.tenant(), p.role(), p.name());
    }

    @ExceptionHandler(java.io.IOException.class)
    public ResponseEntity<Map<String, String>> io(java.io.IOException e) {
        // Only the name: the rest of the path is where the workspace is on this server.
        String missing = e instanceof java.nio.file.NoSuchFileException n && n.getFile() != null
                ? ": there is no file " + java.nio.file.Path.of(n.getFile()).getFileName() : "";
        return ResponseEntity.badRequest().body(Map.of("error", "could not read the config or dataset" + missing));
    }
}
