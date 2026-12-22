package com.lazydevs.agents.server.api;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import com.lazydevs.agents.api.store.ResultNoteStore;
import com.lazydevs.agents.api.store.ResultNoteStore.Note;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;

import io.swagger.v3.oas.annotations.Operation;

/**
 * Comments and outcome overrides on eval results. The scored results are never changed: overrides are a separate,
 * attributed layer, the newest one per case wins, and the run's own pass rate and gate result stay as scored.
 */
@RestController
@RequestMapping("/api/v1")
public class ResultNoteController {

    static final int MAX_COMMENT = 4000;

    private final ResultNoteStore notes;
    private final ResultStore results;
    private final PlatformAudit audit;

    public ResultNoteController(ResultNoteStore notes, ResultStore results, PlatformAudit audit) {
        this.notes = notes;
        this.results = results;
        this.audit = audit;
    }

    /** {@code outcome}: pass or fail to override the case, or null for a comment only. An override needs a comment. {@code trial} defaults to the case's first. */
    public record NoteRequest(String caseId, Integer trial, String outcome, String comment) {}

    public record NoteView(long seq, String caseId, int trial, String outcome, String comment, String actor, String createdAt) {
        static NoteView of(Note n) {
            return new NoteView(n.seq(), n.caseId(), n.trial(), n.outcome(), n.comment(), n.actor(),
                    n.createdAt() == null ? null : n.createdAt().toInstant().toString());
        }
    }

    /**
     * {@code overrides} counts cases whose outcome a person changed; {@code passRateWithOverrides} is the run's pass
     * rate with those outcomes, or null when there are none. The run's scored pass rate is unchanged.
     */
    public record ResultNotes(List<NoteView> notes, int overrides, Double passRateWithOverrides) {}

    @Operation(summary = "List comments and outcome overrides on an eval run's cases")
    @GetMapping("/experiments/{id}/notes")
    public ResultNotes list(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return view(p.tenant(), experiment(p.tenant(), id));
    }

    @Operation(summary = "Comment on a case of an eval run, or override its outcome with a reason")
    @PostMapping("/experiments/{id}/notes")
    public ResultNotes add(HttpServletRequest req, @PathVariable String id, @RequestBody NoteRequest body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        ExperimentResult run = experiment(p.tenant(), id);
        // Without a trial, the case's first one.
        int trial = body.trial() != null ? body.trial() : run.results().stream().filter(c -> c.caseId().equals(body.caseId()))
                .mapToInt(CaseResult::trial).min().orElse(1);
        if (run.results().stream().noneMatch(c -> c.caseId().equals(body.caseId()) && c.trial() == trial)) {
            throw new IllegalArgumentException("eval run " + id + " has no case " + body.caseId() + " trial " + trial);
        }
        String outcome = body.outcome() == null || body.outcome().isBlank() ? null : body.outcome();
        if (outcome != null && !Set.of(CaseResult.PASS, CaseResult.FAIL).contains(outcome)) {
            throw new IllegalArgumentException("outcome must be pass or fail");
        }
        String comment = body.comment() == null ? null : body.comment().strip();
        if (comment != null && comment.isEmpty()) comment = null;
        if (comment == null && outcome == null) throw new IllegalArgumentException("add a comment, an outcome, or both");
        if (outcome != null && comment == null) throw new IllegalArgumentException("say why the outcome is overridden");
        if (comment != null && comment.length() > MAX_COMMENT) throw new IllegalArgumentException("a comment can be at most " + MAX_COMMENT + " characters");
        if (comment != null) comment = SecretRedactor.global().redact(comment);
        notes.add(p.tenant(), new Note(0, run.id(), body.caseId(), trial, outcome, comment, p.actor(), null));
        var detail = Json.object().put("case", body.caseId()).put("trial", trial);
        if (outcome != null) detail.put("outcome", outcome);
        audit.record(p.tenant(), p.actor(), outcome == null ? "result.comment" : "result.override", run.id(), detail);
        return view(p.tenant(), run);
    }

    private ExperimentResult experiment(String tenant, String id) {
        return results.find(tenant, id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private ResultNotes view(String tenant, ExperimentResult run) {
        List<Note> all = notes.list(tenant, run.id());
        Map<String, String> latest = new HashMap<>();
        for (Note n : all) {
            if (n.outcome() != null) latest.put(n.caseId() + "#" + n.trial(), n.outcome());
        }
        Double rate = null;
        if (!latest.isEmpty() && !run.results().isEmpty()) {
            long passed = run.results().stream()
                    .filter(c -> CaseResult.PASS.equals(latest.getOrDefault(c.caseId() + "#" + c.trial(), c.passed() ? CaseResult.PASS : CaseResult.FAIL)))
                    .count();
            rate = (double) passed / run.results().size();
        }
        return new ResultNotes(all.stream().map(NoteView::of).toList(), latest.size(), rate);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }
}
