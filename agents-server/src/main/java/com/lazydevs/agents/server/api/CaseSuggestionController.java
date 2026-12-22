package com.lazydevs.agents.server.api;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lazydevs.agents.api.store.CaseProposalStore.Proposal;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.dataset.CaseSuggestions;
import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;
import io.swagger.v3.oas.annotations.Operation;
import tools.jackson.databind.JsonNode;

/** Suggested dataset cases: a model proposes, a person approves (optionally after editing) or rejects. */
@RestController
@RequestMapping("/api/v1")
public class CaseSuggestionController {

    private final CaseSuggestions suggestions;

    public CaseSuggestionController(CaseSuggestions suggestions) {
        this.suggestions = suggestions;
    }

    /** {@code generator} is the model that writes the cases; {@code guidance} says what kind of cases to write. */
    public record SuggestRequest(String dataset, Integer count, String guidance, JudgeSpec generator) {}

    public record SuggestionView(String id, String dataset, JsonNode proposedCase, String status, String source, String guidance,
                                 String suggestedBy, String createdAt, String decidedBy, String decidedAt, String note) {
        static SuggestionView of(Proposal p) {
            return new SuggestionView(p.id(), p.dataset(), Json.parse(p.caseJson()), p.status(), p.source(), p.guidance(), p.actor(),
                    p.createdAt() == null ? null : p.createdAt().toInstant().toString(), p.decidedBy(),
                    p.decidedAt() == null ? null : p.decidedAt().toInstant().toString(), p.note());
        }
    }

    /** {@code dropped} explains each suggested case that was not kept (invalid, or not a case). */
    public record Suggested(List<SuggestionView> suggestions, List<String> dropped) {}

    /** {@code proposedCase} replaces the suggested case when a person edited it before approving. */
    public record ApproveRequest(JsonNode proposedCase) {}

    public record RejectRequest(String note) {}

    @Operation(summary = "Ask a model to suggest new cases for a dataset; they wait for a person's approval")
    @PostMapping("/dataset-suggestions")
    public Suggested suggest(HttpServletRequest req, @RequestBody SuggestRequest body) throws IOException {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var g = suggestions.generate(p.tenant(), p.actor(), body.dataset(), body.count() == null ? 5 : body.count(), body.guidance(), body.generator());
        return new Suggested(g.proposals().stream().map(SuggestionView::of).toList(), g.dropped());
    }

    @Operation(summary = "List suggested dataset cases, newest first")
    @GetMapping("/dataset-suggestions")
    public List<SuggestionView> list(HttpServletRequest req, @RequestParam(required = false) String dataset,
                                     @RequestParam(required = false) String status, @RequestParam(defaultValue = "100") int limit) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return suggestions.list(p.tenant(), dataset, status, limit).stream().map(SuggestionView::of).toList();
    }

    @Operation(summary = "Approve a suggested case, optionally edited, and add it to its dataset")
    @PostMapping("/dataset-suggestions/{id}/approve")
    public SuggestionView approve(HttpServletRequest req, @PathVariable String id, @RequestBody(required = false) ApproveRequest body) throws IOException {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return SuggestionView.of(suggestions.approve(p.tenant(), p.actor(), id, body == null ? null : body.proposedCase()));
    }

    @Operation(summary = "Reject a suggested case")
    @PostMapping("/dataset-suggestions/{id}/reject")
    public SuggestionView reject(HttpServletRequest req, @PathVariable String id, @RequestBody(required = false) RejectRequest body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return SuggestionView.of(suggestions.reject(p.tenant(), p.actor(), id, body == null ? null : body.note()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return error(HttpStatus.BAD_REQUEST, e);
    }

    @ExceptionHandler(NoSuchElementException.class)
    public ResponseEntity<Map<String, String>> missing(NoSuchElementException e) {
        return error(HttpStatus.NOT_FOUND, e);
    }

    @ExceptionHandler(IllegalStateException.class)
    public ResponseEntity<Map<String, String>> conflict(IllegalStateException e) {
        return error(HttpStatus.CONFLICT, e);
    }

    @ExceptionHandler(Metering.QuotaExceeded.class)
    public ResponseEntity<Map<String, String>> quota(Metering.QuotaExceeded e) {
        return error(HttpStatus.TOO_MANY_REQUESTS, e);
    }

    @ExceptionHandler(CaseSuggestions.GeneratorFailed.class)
    public ResponseEntity<Map<String, String>> generatorFailed(CaseSuggestions.GeneratorFailed e) {
        return error(HttpStatus.BAD_GATEWAY, e);
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, RuntimeException e) {
        return ResponseEntity.status(status).body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }
}
