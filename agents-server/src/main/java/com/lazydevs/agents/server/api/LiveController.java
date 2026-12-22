package com.lazydevs.agents.server.api;

import java.io.IOException;
import java.util.List;
import java.util.Map;

import jakarta.servlet.http.HttpServletRequest;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.lazydevs.agents.api.store.ApprovalStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.runtime.api.ApiAgent;
import com.lazydevs.agents.runtime.model.DeltaSink;
import com.lazydevs.agents.server.harness.AgentService;
import com.lazydevs.agents.server.harness.ApprovalInbox;
import com.lazydevs.agents.server.harness.RunEvents;
import com.lazydevs.agents.server.platform.Metering;
import com.lazydevs.agents.server.tenancy.Principal;
import com.lazydevs.agents.server.tenancy.Role;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;

/**
 * The live parts of the harness API: the approval inbox, a run's events as Server-Sent Events, and API-mode calls
 * that stream the model's text. Streams run on the request's (virtual) thread.
 */
@RestController
@RequestMapping("/api/v1")
public class LiveController {

    private static final long STREAM_TIMEOUT_MS = 30 * 60 * 1000L;

    private final ApprovalInbox inbox;
    private final RunEvents events;
    private final AgentService agents;

    public LiveController(ApprovalInbox inbox, RunEvents events, AgentService agents) {
        this.inbox = inbox;
        this.events = events;
        this.agents = agents;
    }

    // ---- approval inbox -----------------------------------------------------------------------------

    /** One request in the inbox. {@code arguments} is JSON with secrets removed. */
    public record ApprovalView(String id, String runId, String agent, String tool, String arguments, String sideEffect, String reason,
                               String status, String requestedBy, String requestedAt, String expiresAt, String decidedBy,
                               String decidedAt, String note) {
        static ApprovalView of(ApprovalStore.Approval a) {
            return new ApprovalView(a.id(), a.runId(), a.agent(), a.tool(), a.arguments(), a.sideEffect(), a.reason(), a.status().value(),
                    a.requestedBy(), str(a.requestedAt()), str(a.expiresAt()), a.decidedBy(), str(a.decidedAt()), a.note());
        }

        private static String str(Object o) {
            return o == null ? null : o.toString();
        }
    }

    @Operation(summary = "List tool calls waiting for approval (or, with status, past decisions), newest first")
    @GetMapping("/approvals")
    public List<ApprovalView> listApprovals(HttpServletRequest req,
                                            @Parameter(description = "pending (default), approved, denied, expired, cancelled or all")
                                            @RequestParam(defaultValue = "pending") String status,
                                            @RequestParam(defaultValue = "100") int limit) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        ApprovalStore.Status s = "all".equals(status) ? null : parse(status);
        return inbox.list(p.tenant(), s, Math.clamp(limit, 1, 500)).stream().map(ApprovalView::of).toList();
    }

    @Operation(summary = "Get one approval request")
    @GetMapping("/approvals/{id}")
    public ApprovalView getApproval(HttpServletRequest req, @PathVariable String id) {
        Principal p = Principal.of(req).require(Role.VIEWER);
        return inbox.find(p.tenant(), id).map(ApprovalView::of).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public record ApprovalDecision(String note) {}

    @Operation(summary = "Approve a tool call. The run continues with it")
    @PostMapping("/approvals/{id}/approve")
    public ApprovalView approve(HttpServletRequest req, @PathVariable String id, @RequestBody(required = false) ApprovalDecision body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return ApprovalView.of(inbox.decide(p.tenant(), p.actor(), id, true, body == null ? null : body.note()));
    }

    @Operation(summary = "Deny a tool call. The run continues without it")
    @PostMapping("/approvals/{id}/deny")
    public ApprovalView deny(HttpServletRequest req, @PathVariable String id, @RequestBody(required = false) ApprovalDecision body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        return ApprovalView.of(inbox.decide(p.tenant(), p.actor(), id, false, body == null ? null : body.note()));
    }

    // ---- live run events ----------------------------------------------------------------------------

    /**
     * Events: started, step, text (streamed model text, a preview to show as plain text), restart (drop the text of
     * this step), model, tool_call, tool_result, approval_requested, approval_decided, finished. Each event's id is
     * its sequence number; reconnect with Last-Event-ID to resume. When this server holds no events for the run
     * (it ran on another node or long ago), one "finished" or "state" event with the stored state is sent.
     */
    @Operation(summary = "Stream an agentic run's live events (Server-Sent Events)")
    @GetMapping(value = "/agent-runs/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter runEvents(HttpServletRequest req, @PathVariable String id,
                                @RequestHeader(value = "Last-Event-ID", required = false) String lastEventId) throws IOException {
        Principal p = Principal.of(req).require(Role.VIEWER);
        var state = agents.run(p.tenant(), id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        long after = parseSeq(lastEventId);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        RunEvents.Subscriber sub = e -> {
            emitter.send(SseEmitter.event().id(Long.toString(e.seq())).name(e.type()).data(Json.write(e.data()), MediaType.APPLICATION_JSON));
            if (RunEvents.FINISHED.equals(e.type())) emitter.complete();
            return true;
        };
        emitter.onCompletion(() -> events.unsubscribe(id, sub));
        emitter.onTimeout(() -> {
            events.unsubscribe(id, sub);
            emitter.complete();
        });
        emitter.onError(t -> events.unsubscribe(id, sub));
        if (!events.subscribe(p.tenant(), id, after, sub)) {
            boolean done = state.finishedAt() != null;
            var data = Json.object().put("status", state.status()).put("answer", state.answer()).put("traceId", state.traceId());
            emitter.send(SseEmitter.event().name(done ? RunEvents.FINISHED : "state").data(Json.write(data), MediaType.APPLICATION_JSON));
            emitter.complete();
        }
        return emitter;
    }

    // ---- streaming API-mode calls -------------------------------------------------------------------

    /**
     * Like /invoke, with the model's text streamed as "text" events while it is generated (a preview: secrets are
     * removed, but it is not yet validated), "restart" when a fallback model or a schema repair starts over, then
     * one "result" event with the validated output, as /invoke returns it.
     */
    @Operation(summary = "Call an API-mode agent and stream its reply (Server-Sent Events)")
    @PostMapping(value = "/agents/{name}/invoke/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter invokeStream(HttpServletRequest req, @PathVariable String name, @RequestParam(required = false) String version,
                                   @RequestBody ApiAgent.Request body) {
        Principal p = Principal.of(req).require(Role.EDITOR);
        SseEmitter emitter = new SseEmitter(STREAM_TIMEOUT_MS);
        DeltaSink sink = new DeltaSink() {
            @Override
            public void delta(String text) {
                send(emitter, "text", Json.write(Json.object().put("text", text)));
            }

            @Override
            public void restart(String failedModel, String reason) {
                send(emitter, "restart", Json.write(Json.object().put("model", failedModel).put("reason", reason)));
            }
        };
        Thread.ofVirtual().name("invoke-stream").start(() -> {
            try {
                var res = agents.invoke(p.tenant(), p.actor(), name, version, body, sink);
                var out = new HarnessController.InvokeResult(res.output(), res.valid(), res.errors(), res.model(), res.trace().caseId(), res.trace().usage());
                send(emitter, "result", Json.write(out));
                emitter.complete();
            } catch (Metering.QuotaExceeded e) {
                send(emitter, "error", Json.write(Json.object().put("status", 429).put("error", e.getMessage())));
                emitter.complete();
            } catch (RuntimeException e) {
                int status = e instanceof IllegalArgumentException ? 400 : e instanceof ResponseStatusException r ? r.getStatusCode().value() : 500;
                String msg = status == 500 ? "the call failed" : SecretRedactor.global().redact(String.valueOf(e.getMessage()));
                send(emitter, "error", Json.write(Json.object().put("status", status).put("error", msg)));
                emitter.complete();
            }
        });
        return emitter;
    }

    private static void send(SseEmitter emitter, String name, String json) {
        try {
            emitter.send(SseEmitter.event().name(name).data(json, MediaType.APPLICATION_JSON));
        } catch (IOException | IllegalStateException e) {
            // The client went away; the call still finishes and is traced.
        }
    }

    private static ApprovalStore.Status parse(String status) {
        try {
            return ApprovalStore.Status.of(status);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown status " + status);
        }
    }

    private static long parseSeq(String lastEventId) {
        if (lastEventId == null || lastEventId.isBlank()) return 0;
        try {
            return Math.max(0, Long.parseLong(lastEventId.strip()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @ExceptionHandler(ApprovalInbox.NotAllowed.class)
    public ResponseEntity<Map<String, String>> notAllowed(ApprovalInbox.NotAllowed e) {
        HttpStatus s = e.conflict ? HttpStatus.CONFLICT : e.getMessage().startsWith("no approval") ? HttpStatus.NOT_FOUND : HttpStatus.FORBIDDEN;
        return ResponseEntity.status(s).body(Map.of("error", e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> bad(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("error", SecretRedactor.global().redact(String.valueOf(e.getMessage()))));
    }
}
