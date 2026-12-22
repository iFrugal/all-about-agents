package com.lazydevs.agents.server.api;

import java.io.IOException;
import java.util.List;
import java.util.Map;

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

import com.lazydevs.agents.api.store.ReleaseStore;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.server.release.PublishService;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;

/** Publish gate: which version of an agent callers get, and how it got there. */
@RestController
@RequestMapping("/api/v1")
public class ReleaseController {

    private final PublishService publish;

    public ReleaseController(PublishService publish) {
        this.publish = publish;
    }

    /** One change of the live version. {@code action} is publish, rollback or force. */
    public record ReleaseView(long seq, String agent, String version, String action, String experimentId, String actor, String note,
                              String createdAt) {
        static ReleaseView of(ReleaseStore.Release r) {
            return new ReleaseView(r.seq(), r.agent(), r.version(), r.action().value(), r.experimentId(), r.actor(), r.note(),
                    r.createdAt() == null ? null : r.createdAt().toInstant().toString());
        }
    }

    /** The live version (null until one is published) and the newest changes first. */
    public record Releases(String agent, String liveVersion, List<ReleaseView> history) {}

    @Operation(summary = "Live version of an agent and its release history")
    @GetMapping("/agents/{name}/releases")
    public Releases releases(HttpServletRequest req, @PathVariable String name, @RequestParam(defaultValue = "50") int limit) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return new Releases(name, publish.live(p.tenant(), name).map(ReleaseStore.Release::version).orElse(null),
                publish.history(p.tenant(), name, limit).stream().map(ReleaseView::of).toList());
    }

    /** {@code config} is an eval suite in the workspace whose target is this agent; {@code baseline} is optional. */
    public record PublishRequest(String version, String config, String baseline) {}

    /** {@code reasons} says why the gate blocked it; empty when published. */
    public record PublishResult(boolean published, String agent, String version, String experimentId, List<String> reasons,
                                ReleaseView release) {}

    @Operation(summary = "Run the suite against this exact version and make it live if the release gate passes")
    @ApiResponse(responseCode = "200", description = "Published")
    @ApiResponse(responseCode = "409", description = "Blocked by the release gate: see reasons",
            content = @Content(schema = @Schema(implementation = PublishResult.class)))
    @PostMapping("/agents/{name}/publish")
    public ResponseEntity<PublishResult> publish(HttpServletRequest req, @PathVariable String name, @RequestBody PublishRequest body)
            throws IOException {
        Principal p = Principal.of(req).require(Role.EDITOR);
        var o = publish.publish(p.tenant(), p.actor(), name, body.version(), body.config(), body.baseline());
        var res = new PublishResult(o.published(), o.agent(), o.version(), o.experimentId(), o.reasons(),
                o.release() == null ? null : ReleaseView.of(o.release()));
        return ResponseEntity.status(o.published() ? HttpStatus.OK : HttpStatus.CONFLICT).body(res);
    }

    /** {@code note} says why; required for force. */
    public record ReleaseChange(String version, String note) {}

    @Operation(summary = "Make a version that was published before live again")
    @PostMapping("/agents/{name}/rollback")
    public ReleaseView rollback(HttpServletRequest req, @PathVariable String name, @RequestBody ReleaseChange body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return ReleaseView.of(publish.rollback(p.tenant(), p.actor(), name, body.version(), body.note()));
    }

    @Operation(summary = "Publish without the release gate (administrators only; the reason is kept in the history)")
    @PostMapping("/agents/{name}/force-publish")
    public ReleaseView force(HttpServletRequest req, @PathVariable String name, @RequestBody ReleaseChange body) {
        Principal p = Principal.of(req).require(Role.ADMIN);
        return ReleaseView.of(publish.force(p.tenant(), p.actor(), name, body.version(), body.note()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }

    @ExceptionHandler(Metering.QuotaExceeded.class)
    public ResponseEntity<Map<String, String>> quota(RuntimeException e) {
        return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS).body(Map.of("error", e.getMessage()));
    }
}
