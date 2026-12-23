package com.lazydevs.agents.server.api;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.review.ReviewAssignments;
import com.lazydevs.agents.server.review.ReviewService;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;
import io.swagger.v3.oas.annotations.Operation;

/** Who reviews what, and how far reviewers agree with each other. */
@RestController
@RequestMapping("/api/v1")
public class ReviewerController {

    private final ReviewAssignments assignments;
    private final ReviewService reviews;

    public ReviewerController(ReviewAssignments assignments, ReviewService reviews) {
        this.assignments = assignments;
        this.reviews = reviews;
    }

    /** {@code reviewers}: names of reviewers' keys. {@code perItem}: how many of the reviewers each open item goes to (more than one measures their agreement). */
    public record AssignRequest(List<String> reviewers, Integer perItem, String judgeKey, Integer limit) {}

    @Operation(summary = "Give open review items to named reviewers, least-loaded first")
    @PostMapping("/reviews/assign")
    public ReviewAssignments.Assigned assign(HttpServletRequest req, @RequestBody AssignRequest body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return assignments.assign(p.tenant(), p.actor(), body.reviewers(), body.perItem() == null ? 1 : body.perItem(), body.judgeKey(),
                body.limit() == null ? 500 : body.limit());
    }

    @Operation(summary = "List the review items given to you that you have not labeled yet")
    @GetMapping("/reviews/mine")
    public List<ReviewService.Item> mine(HttpServletRequest req, @RequestParam(defaultValue = "50") int limit) {
        Principal p = Principal.of(req).require(Role.REVIEWER);
        Set<String> ids = new HashSet<>();
        assignments.mine(p.tenant(), p.name(), Math.min(Math.max(limit, 1), 500)).forEach(i -> ids.add(i.id()));
        return reviews.queue(p.tenant(), null, ReviewAssignments.SCAN_LIMIT).stream().filter(i -> ids.contains(i.id())).toList();
    }

    @Operation(summary = "How far reviewers agree with each other on items several of them labeled")
    @GetMapping("/reviews/agreement")
    public ReviewAssignments.Report agreement(HttpServletRequest req, @RequestParam(required = false) String judgeKey) {
        return assignments.agreement(Principal.of(req).require(Role.VIEWER).tenant(), judgeKey);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }
}
