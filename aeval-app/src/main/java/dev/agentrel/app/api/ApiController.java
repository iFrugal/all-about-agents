package dev.agentrel.app.api;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.UUID;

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

import dev.agentrel.app.canary.CanaryService;
import dev.agentrel.app.review.ReviewService;
import dev.agentrel.app.service.EvalService;
import dev.agentrel.app.service.Promoter;
import dev.agentrel.app.service.Workspace;
import dev.agentrel.app.store.ResultStore;
import dev.agentrel.app.store.TraceStore;
import dev.agentrel.app.tenancy.ApiKeyService;
import dev.agentrel.app.tenancy.PlatformAudit;
import dev.agentrel.app.tenancy.Principal;
import dev.agentrel.app.tenancy.Role;
import dev.agentrel.core.drift.DriftDetector;
import dev.agentrel.core.drift.RunComparison;
import dev.agentrel.core.gate.ReleaseGate;
import dev.agentrel.core.json.Json;
import dev.agentrel.core.model.CaseResult;
import dev.agentrel.core.model.ExperimentResult;
import dev.agentrel.core.otel.OtelTraceMapper;
import dev.agentrel.core.report.ReliabilityReport;
import dev.agentrel.core.run.Runner;
import dev.agentrel.core.security.SecretRedactor;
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
    private final Map<String, Map<String, Object>> jobs = new ConcurrentHashMap<>();
    private final ReviewService reviews;
    private final Promoter promoter;
    private final dev.agentrel.app.platform.Metering metering;
    private final dev.agentrel.app.platform.Retention retention;

    public ApiController(EvalService eval, ResultStore store, TraceStore traces, CanaryService canaries, Workspace workspace,
                         ApiKeyService keys, PlatformAudit audit, ReviewService reviews, Promoter promoter,
                         dev.agentrel.app.platform.Metering metering, dev.agentrel.app.platform.Retention retention) {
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

    // ---- experiments -------------------------------------------------------------------------------

    @GetMapping("/experiments")
    public List<ResultStore.ExperimentRow> experiments(HttpServletRequest req, @RequestParam(required = false) String name,
                                                       @RequestParam(defaultValue = "50") int limit) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return store.list(p.tenant(), name, Math.min(limit, 500));
    }

    @GetMapping("/experiments/{id}")
    public Map<String, Object> experiment(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        ExperimentResult r = find(p, id);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("id", r.id());
        out.put("name", r.name());
        out.put("startedAt", r.startedAt());
        out.put("passed", r.passed());
        out.put("summary", r.summary());
        out.put("stamp", r.stamp());
        return out;
    }

    @GetMapping("/experiments/{id}/results")
    public List<CaseResult> results(HttpServletRequest req, @PathVariable String id,
                                    @RequestParam(defaultValue = "false") boolean failed, @RequestParam(required = false) String tag) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return find(p, id).results().stream().filter(c -> (!failed || !c.passed()) && (tag == null || c.tags().contains(tag))).toList();
    }

    @GetMapping(value = "/experiments/{id}/report", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> report(HttpServletRequest req, @PathVariable String id, @RequestParam(required = false) String baseline) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        ExperimentResult r = find(p, id);
        DriftDetector.Report drift = baseline == null ? null : new DriftDetector(DriftDetector.Settings.DEFAULT).compare(find(p, baseline), r);
        return ResponseEntity.ok()
                .header("Content-Security-Policy", "default-src 'none'; style-src 'unsafe-inline'; frame-ancestors 'none'")
                .contentType(MediaType.TEXT_HTML)
                .body(ReliabilityReport.html(r, drift, null));
    }

    @GetMapping("/compare")
    public Map<String, Object> compare(HttpServletRequest req, @RequestParam String baseline, @RequestParam String current) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        DriftDetector.Report rep = new DriftDetector(DriftDetector.Settings.DEFAULT).compare(find(p, baseline), find(p, current));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("headline", rep.headline());
        out.put("alert", rep.alert());
        out.put("attribution", rep.attribution());
        out.put("regressed", rep.comparison().regressions());
        out.put("improved", rep.comparison().improvements());
        out.put("scorerDeltas", rep.scorerDeltas());
        out.put("dependencyDrift", dev.agentrel.core.drift.DependencyDrift.compare(find(p, baseline), find(p, current)));
        return out;
    }

    // ---- runs and the gate --------------------------------------------------------------------------

    public record RunRequest(String config, String baseline) {}

    @PostMapping("/runs")
    public ResponseEntity<Map<String, Object>> startRun(HttpServletRequest req, @RequestBody RunRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var prepared = eval.prepare(workspace.resolve(body.config()));
        String jobId = "job_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        Map<String, Object> job = new ConcurrentHashMap<>(Map.of("id", jobId, "status", "running", "tenant", p.tenant()));
        jobs.put(jobId, job);
        audit.record(p.tenant(), p.actor(), "run.start", body.config(), null);
        Thread.ofVirtual().start(() -> {
            try {
                ExperimentResult r = eval.run(p.tenant(), prepared, Runner.Listener.NONE);
                job.put("experimentId", r.id());
                job.put("passRate", r.summary().passRate());
                job.put("status", "done");
            } catch (RuntimeException e) {
                job.put("status", "failed");
                job.put("error", SecretRedactor.global().redact(String.valueOf(e.getMessage())));
            }
        });
        return ResponseEntity.status(HttpStatus.ACCEPTED).header(HttpHeaders.LOCATION, "/api/v1/runs/" + jobId).body(job);
    }

    @GetMapping("/runs/{jobId}")
    public Map<String, Object> run(HttpServletRequest req, @PathVariable String jobId) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        Map<String, Object> job = jobs.get(jobId);
        if (job == null || !p.tenant().equals(job.get("tenant"))) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return job;
    }

    @PostMapping("/gate")
    public ResponseEntity<Map<String, Object>> gate(HttpServletRequest req, @RequestBody RunRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        ExperimentResult base = body.baseline() == null ? null : find(p, body.baseline());
        var prepared = eval.prepare(workspace.resolve(body.config()));
        ExperimentResult r = eval.run(p.tenant(), prepared, Runner.Listener.NONE);
        var v = new ReleaseGate(ReleaseGate.Settings.DEFAULT).evaluate(r, base, eval.injectionScorers(prepared));
        audit.record(p.tenant(), p.actor(), "gate.evaluate", body.config(), Json.object().put("pass", v.pass()).put("experiment", r.id()));
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("pass", v.pass());
        out.put("experimentId", r.id());
        out.put("reasons", v.reasons());
        return ResponseEntity.status(v.pass() ? HttpStatus.OK : HttpStatus.CONFLICT).body(out);
    }

    // ---- baselines ----------------------------------------------------------------------------------

    @PutMapping("/baselines/{name}")
    public Map<String, String> setBaseline(HttpServletRequest req, @PathVariable String name, @RequestBody Map<String, String> body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        store.setBaseline(p.tenant(), name, body.get("experimentId"));
        audit.record(p.tenant(), p.actor(), "baseline.set", name, Json.object().put("experimentId", body.get("experimentId")));
        return Map.of("baseline", name, "experimentId", body.get("experimentId"));
    }

    // ---- traces (OpenTelemetry OTLP/HTTP JSON) ------------------------------------------------------

    @PostMapping(value = {"/traces", "/otlp/v1/traces"}, consumes = MediaType.APPLICATION_JSON_VALUE)
    public Map<String, Object> ingest(HttpServletRequest req, @RequestBody JsonNode otlp,
                                      @RequestParam(defaultValue = "otel") String source,
                                      @RequestParam(defaultValue = "1.0") double sampleRate) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        if (!source.matches("[a-z0-9_-]{1,32}")) {
            throw new IllegalArgumentException("source must be 1-32 lowercase letters, digits, '-' or '_'");
        }
        var mapped = new OtelTraceMapper().map(otlp);
        List<String> ids = mapped.stream().filter(m -> TraceStore.sampled(m.traceId(), sampleRate))
                .map(m -> traces.save(p.tenant(), source, m.traceId(), m.trace(), m.raw())).toList();
        return Map.of("received", mapped.size(), "stored", ids.size(), "ids", ids);
    }

    @GetMapping("/traces")
    public List<TraceStore.Row> listTraces(HttpServletRequest req, @RequestParam(required = false) String source,
                                           @RequestParam(defaultValue = "50") int limit) {
        return traces.list(Principal.of(req).require(Role.VIEWER).tenant(), source, Math.min(limit, 500));
    }

    public record PromoteRequest(String dataset, String caseId, List<String> expect) {}

    @PostMapping("/traces/{id}/promote")
    public JsonNode promote(HttpServletRequest req, @PathVariable String id, @RequestBody PromoteRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return promoter.promote(p.tenant(), p.actor(), id, body.dataset(), body.caseId(),
                body.expect() == null ? List.of("end_state", "tool_calls") : body.expect());
    }

    // ---- human review and judge calibration ---------------------------------------------------------

    public record EnqueueRequest(String experimentId, String config, Double sampleRate, Double band) {}

    @PostMapping("/reviews")
    public Map<String, Object> enqueue(HttpServletRequest req, @RequestBody EnqueueRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var prepared = eval.prepare(workspace.resolve(body.config()));
        String id = find(p, body.experimentId()).id();
        int n = reviews.enqueue(p.tenant(), p.actor(), id, prepared.loaded().config().scorers(), prepared.loaded().config().judgeOrDefault(),
                body.sampleRate() == null ? 0.2 : body.sampleRate(), body.band() == null ? 0.15 : body.band());
        return Map.of("queued", n, "experimentId", id);
    }

    @GetMapping("/reviews")
    public List<ReviewService.Item> reviewQueue(HttpServletRequest req, @RequestParam(defaultValue = "open") String status,
                                                @RequestParam(defaultValue = "50") int limit) {
        Principal p = Principal.of(req).require(Role.REVIEWER);
        return reviews.queue(p.tenant(), "all".equals(status) ? null : status, Math.min(limit, 500));
    }

    @GetMapping("/reviews/{id}")
    public Map<String, Object> reviewItem(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.REVIEWER);
        return reviews.detail(p.tenant(), id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record LabelRequest(Boolean pass, String comment) {}

    @PutMapping("/reviews/{id}/label")
    public Map<String, Object> label(HttpServletRequest req, @PathVariable String id, @RequestBody LabelRequest body) {
        Principal p = Principal.of(req).require(Role.REVIEWER);
        if (body.pass() == null) {
            throw new IllegalArgumentException("pass (true or false) is required");
        }
        reviews.label(p.tenant(), p.actor(), id, body.pass(), body.comment());
        return Map.of("item", id, "pass", body.pass());
    }

    @GetMapping("/calibrations")
    public List<ReviewService.Calibration> calibrations(HttpServletRequest req) {
        return reviews.calibrations(Principal.of(req).require(Role.VIEWER).tenant());
    }

    public record CalibrateRequest(String config, String scorer, Boolean recheck) {}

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

    @GetMapping("/schedules")
    public List<CanaryService.Schedule> schedules(HttpServletRequest req) {
        return canaries.list(Principal.of(req).require(Role.VIEWER).tenant());
    }

    @PutMapping("/schedules/{name}")
    public Map<String, Object> putSchedule(HttpServletRequest req, @PathVariable String name, @RequestBody CanaryService.Schedule s) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var schedule = new CanaryService.Schedule(name, s.configPath(), s.baseline(), s.cron(), s.webhookUrl(), s.enabled(), null);
        canaries.upsert(p.tenant(), schedule);
        audit.record(p.tenant(), p.actor(), "schedule.put", name, Json.tree(schedule));
        return Map.of("schedule", name);
    }

    @PostMapping("/schedules/{name}/run")
    public Map<String, Object> runSchedule(HttpServletRequest req, @PathVariable String name) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var s = canaries.list(p.tenant()).stream().filter(x -> x.name().equals(name)).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        var o = canaries.runOnce(p.tenant(), s);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("experimentId", o.result().id());
        out.put("alert", o.report().alert());
        out.put("headline", o.report().headline());
        out.put("attribution", o.report().attribution().summary());
        out.put("alertId", o.alertId());
        out.put("flipped", o.report().comparison().regressions().stream().map(RunComparison.CaseDelta::caseId).toList());
        return out;
    }

    @GetMapping("/alerts")
    public List<Map<String, Object>> alerts(HttpServletRequest req, @RequestParam(defaultValue = "50") int limit) {
        return canaries.alerts(Principal.of(req).require(Role.VIEWER).tenant(), Math.min(limit, 500));
    }

    // ---- keys and audit (admin) ---------------------------------------------------------------------

    public record KeyRequest(String tenant, String name, Role role) {}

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

    @GetMapping("/keys")
    public List<Map<String, Object>> listKeys(HttpServletRequest req) {
        return keys.list(Principal.of(req).require(Role.ADMIN).tenant());
    }

    @DeleteMapping("/keys/{id}")
    public Map<String, String> revokeKey(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        keys.revoke(p.tenant(), id, p.actor());
        return Map.of("revoked", id);
    }

    @GetMapping("/audit")
    public Map<String, Object> audit(HttpServletRequest req, @RequestParam(defaultValue = "100") int limit) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        Long broken = audit.verify(p.tenant());
        return Map.of("intact", broken == null, "brokenAt", broken == null ? -1 : broken, "entries", audit.recent(p.tenant(), Math.min(limit, 1000)));
    }

    // ---- helpers ------------------------------------------------------------------------------------

    private ExperimentResult find(Principal p, String idOrBaseline) {
        return store.find(p.tenant(), idOrBaseline)
                .or(() -> store.baseline(p.tenant(), idOrBaseline).flatMap(x -> store.find(p.tenant(), x)))
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }

    @ExceptionHandler(dev.agentrel.app.platform.Metering.QuotaExceeded.class)
    public ResponseEntity<Map<String, String>> quota(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", e.getMessage()));
    }

    // ---- usage and retention ------------------------------------------------------------------------

    @GetMapping("/usage")
    public Map<String, Object> usage(HttpServletRequest req, @RequestParam(defaultValue = "30") int days) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return Map.of("days", metering.recent(p.tenant(), Math.min(days, 366)), "limits", metering.limits());
    }

    @GetMapping("/retention")
    public Map<String, Object> retentionPlan(HttpServletRequest req) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return Map.of("settings", retention.settings(), "wouldDelete", retention.plan(p.tenant(), java.time.Instant.now()));
    }

    @PostMapping("/retention/purge")
    public dev.agentrel.app.platform.Retention.Plan purge(HttpServletRequest req) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return retention.purge(p.tenant(), p.actor(), java.time.Instant.now());
    }

    @GetMapping("/me")
    public Map<String, Object> me(HttpServletRequest req) {
        Principal p = Principal.of(req);
        return Map.of("tenant", p.tenant(), "role", p.role(), "name", p.name());
    }

    @ExceptionHandler(java.io.IOException.class)
    public ResponseEntity<Map<String, String>> io(java.io.IOException e) {
        return ResponseEntity.badRequest().body(Map.of("error", "could not read the config or dataset"));
    }
}
