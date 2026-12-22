package com.lazydevs.agents.server.api;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.lazydevs.agents.api.store.JudgeCheckStore.Check;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.canary.CheckRunner;
import com.lazydevs.agents.server.review.JudgeChecks;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;

import io.swagger.v3.oas.annotations.Operation;

/** Scheduled judge drift checks: an LLM judge re-scores its human-labeled items on a schedule and alerts when agreement falls. */
@RestController
@RequestMapping("/api/v1")
public class JudgeCheckController {

    private final JudgeChecks checks;

    public JudgeCheckController(JudgeChecks checks) {
        this.checks = checks;
    }

    /** {@code cron}: six-field Spring cron in UTC. {@code maxDrop}: the largest fall in kappa that is not an alert (default 0.1).
     * A missing {@code webhookUrl} keeps the stored one; an empty one removes it. */
    public record JudgeCheckRequest(String config, String scorer, String cron, String webhookUrl, Double maxDrop, Boolean enabled) {}

    /** {@code webhook} says whether alerts also go to a webhook; its address is not shown. After a run, {@code lastKappa} or
     * {@code lastError} is set; neither means that it is still running, or that its server stopped before the end. {@code nextRunAt} is null when the check is off. */
    public record JudgeCheckView(String name, String config, String scorer, String cron, boolean webhook, double maxDrop, boolean enabled,
                                 String lastRunAt, Double lastKappa, String lastError, String nextRunAt) {
        static JudgeCheckView of(Check c, java.time.Instant next) {
            return new JudgeCheckView(c.name(), c.configPath(), c.scorer(), c.cron(), c.webhookUrl() != null, c.maxDrop(), c.enabled(),
                    c.lastRunAt() == null ? null : c.lastRunAt().toInstant().toString(), c.lastKappa(), c.lastError(),
                    next == null ? null : next.toString());
        }
    }

    private JudgeCheckView view(Check c) {
        return JudgeCheckView.of(c, checks.next(c));
    }

    public record JudgeCheckRun(int n, double kappa, Double previousKappa, boolean canGate, boolean alert, String headline, String alertId) {}

    @Operation(summary = "List scheduled judge drift checks")
    @GetMapping("/judge-checks")
    public List<JudgeCheckView> list(HttpServletRequest req) {
        return checks.list(Principal.of(req).require(Role.VIEWER).tenant()).stream().map(this::view).toList();
    }

    @Operation(summary = "Create or replace a scheduled judge drift check")
    @PutMapping("/judge-checks/{name}")
    public JudgeCheckView put(HttpServletRequest req, @PathVariable String name, @RequestBody JudgeCheckRequest body) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return view(checks.put(p.tenant(), p.actor(), new JudgeChecks.Settings(name, body.config(), body.scorer(), body.cron(), body.webhookUrl(),
                body.maxDrop(), body.enabled() == null || body.enabled())));
    }

    @Operation(summary = "Run a judge drift check now and wait for the result")
    @PostMapping("/judge-checks/{name}/run")
    public JudgeCheckRun run(HttpServletRequest req, @PathVariable String name) throws Exception {
        Principal p = Principal.of(req).require(Role.EDITOR);
        if (checks.find(p.tenant(), name).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        var o = checks.runNow(p.tenant(), p.actor(), name);
        return new JudgeCheckRun(o.calibration().n(), o.calibration().kappa(), o.previousKappa(), o.calibration().canGate(), o.alert(), o.headline(),
                o.alertId());
    }

    @Operation(summary = "Remove a judge drift check")
    @DeleteMapping("/judge-checks/{name}")
    public ResponseEntity<Void> delete(HttpServletRequest req, @PathVariable String name) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return checks.delete(p.tenant(), p.actor(), name) ? ResponseEntity.noContent().build() : ResponseEntity.notFound().build();
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }

    @ExceptionHandler(CheckRunner.AlreadyRunning.class)
    public ResponseEntity<Map<String, String>> alreadyRunning(CheckRunner.AlreadyRunning e) {
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(CheckRunner.CheckFailed.class)
    public ResponseEntity<Map<String, String>> checkFailed(CheckRunner.CheckFailed e) {
        return ResponseEntity.internalServerError().body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(java.io.IOException.class)
    public ResponseEntity<Map<String, String>> io(java.io.IOException e) {
        return ResponseEntity.badRequest().body(Map.of("error", CheckRunner.reason(e)));
    }
}
