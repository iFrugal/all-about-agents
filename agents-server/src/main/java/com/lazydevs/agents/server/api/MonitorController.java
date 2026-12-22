package com.lazydevs.agents.server.api;

import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.lazydevs.agents.api.store.MonitorStore.Monitor;
import com.lazydevs.agents.api.store.MonitorStore.OnlineScore;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.harness.AgentCatalog;
import com.lazydevs.agents.server.online.OnlineEvals;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;

import io.swagger.v3.oas.annotations.Operation;
import tools.jackson.databind.JsonNode;

/** Online evals: score a sample of an agent's production calls with scorers that need no expected answer. */
@RestController
@RequestMapping("/api/v1")
public class MonitorController {

    private final OnlineEvals online;
    private final AgentCatalog catalog;

    public MonitorController(OnlineEvals online, AgentCatalog catalog) {
        this.online = online;
        this.catalog = catalog;
    }

    /** {@code rate} is the share of calls scored, from 0 to 1. Command scorers and scorers that need an expected answer are refused. */
    public record MonitorRequest(double rate, List<ScorerSpec> scorers, JudgeSpec judge, Double passThreshold, Boolean enabled) {}

    public record MonitorView(String agent, double rate, List<ScorerSpec> scorers, JudgeSpec judge, Double passThreshold, boolean enabled,
                              String updatedBy, String updatedAt) {
        static MonitorView of(Monitor m) {
            return new MonitorView(m.agent(), m.rate(), m.scorers(), m.judge(), m.passThreshold(), m.enabled(), m.updatedBy(),
                    m.updatedAt() == null ? null : m.updatedAt().toInstant().toString());
        }
    }

    /** {@code score} is null and {@code error} says why when the outcome is "error": the call could not be scored. */
    public record OnlineScoreView(long seq, String version, String traceId, String outcome, Double score, String gateFailed, JsonNode scores,
                                  String error, String createdAt) {
        static OnlineScoreView of(OnlineScore s) {
            return new OnlineScoreView(s.seq(), s.version(), s.traceId(), s.outcome(), s.errored() ? null : (Double) s.score(), s.gateFailed(), s.scores(),
                    s.error(), s.createdAt() == null ? null : s.createdAt().toInstant().toString());
        }
    }

    /** {@code monitor} is null when the agent has none. The summary covers the recent scores returned. */
    public record MonitorReport(MonitorView monitor, OnlineEvals.Summary summary, List<OnlineScoreView> recent) {}

    @Operation(summary = "Get an agent's live-traffic monitor, a summary of recent scores and the scores themselves")
    @GetMapping("/agents/{name}/monitor")
    public MonitorReport get(HttpServletRequest req, @PathVariable String name, @RequestParam(defaultValue = "50") int limit) {
        String tenant = Principal.of(req).require(Role.VIEWER).tenant();
        int n = Math.clamp(limit, 1, 500);
        var recent = online.recent(tenant, name, n);
        return new MonitorReport(online.find(tenant, name).map(MonitorView::of).orElse(null), online.summary(tenant, name, recent),
                recent.stream().map(OnlineScoreView::of).toList());
    }

    @Operation(summary = "Set an agent's live-traffic monitor")
    @PutMapping("/agents/{name}/monitor")
    public MonitorView put(HttpServletRequest req, @PathVariable String name, @RequestBody MonitorRequest body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        if (catalog.find(p.tenant(), name, null).isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "no agent " + name);
        return MonitorView.of(online.put(p.tenant(), p.actor(), name, body.rate(), body.scorers(), body.judge(), body.passThreshold(),
                body.enabled() == null || body.enabled()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }
}
