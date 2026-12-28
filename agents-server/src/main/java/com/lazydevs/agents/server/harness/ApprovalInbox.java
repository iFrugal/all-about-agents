package com.lazydevs.agents.server.harness;

import com.lazydevs.agents.runtime.agentic.RunStatus;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import com.lazydevs.agents.api.store.AgentRunStore;
import com.lazydevs.agents.api.store.ApprovalStore;
import com.lazydevs.agents.api.store.ApprovalStore.Approval;
import com.lazydevs.agents.api.store.ApprovalStore.Status;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.ApprovalHandler;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.runtime.agentic.Cancellation;
import com.lazydevs.agents.server.tenancy.PlatformAudit;

/**
 * The approval inbox (OWASP ASI09, human-agent trust). A tool call that needs approval during an agentic run is
 * stored as a pending request, and the run's virtual thread waits for a person to approve or deny it, the request to
 * expire, or the run to be cancelled. Anything but an explicit approval is a denial.
 *
 * <p>The decision is taken from the store, so a person can decide on any node; a decision made on this node also
 * wakes the run at once. Arguments are stored and shown with secrets removed.
 */
@Service
public class ApprovalInbox {

    private static final int MAX_ARGUMENTS = 8000;

    private final ApprovalStore store;
    private final AgentRunStore runs;
    private final PlatformAudit audit;
    private final RunEvents events;
    private final Duration timeout;
    private final Duration poll;
    private final boolean selfApproval;
    private final Clock clock;
    private final Map<String, CompletableFuture<Status>> waiting = new ConcurrentHashMap<>();

    @Autowired
    public ApprovalInbox(ApprovalStore store, AgentRunStore runs, PlatformAudit audit, RunEvents events,
                         @Value("${agents.approvals.timeout:PT30M}") Duration timeout,
                         @Value("${agents.approvals.poll:PT2S}") Duration poll,
                         @Value("${agents.approvals.allow-self-approval:true}") boolean selfApproval) {
        this(store, runs, audit, events, timeout, poll, selfApproval, Clock.systemUTC());
    }

    ApprovalInbox(ApprovalStore store, AgentRunStore runs, PlatformAudit audit, RunEvents events, Duration timeout, Duration poll,
                  boolean selfApproval, Clock clock) {
        this.store = store;
        this.runs = runs;
        this.audit = audit;
        this.events = events;
        this.timeout = timeout;
        this.poll = poll;
        this.selfApproval = selfApproval;
        this.clock = clock;
    }

    /** Thrown when a decision is not allowed: the request is missing, already decided, or the actor may not decide it. */
    public static final class NotAllowed extends RuntimeException {
        public final boolean conflict;

        NotAllowed(String message, boolean conflict) {
            super(message);
            this.conflict = conflict;
        }
    }

    /** The handler for one run: each request waits in the inbox. */
    public ApprovalHandler forRun(String tenant, String runId, String agent, String requestedBy, Cancellation cancel) {
        return new ApprovalHandler() {
            @Override
            public boolean approve(Request r) {
                return answer(r) == Answer.APPROVED;
            }

            @Override
            public Answer answer(Request r) {
                return switch (await(tenant, runId, agent, requestedBy, cancel, r)) {
                    case APPROVED -> Answer.APPROVED;
                    case EXPIRED -> Answer.EXPIRED;
                    case CANCELLED -> Answer.CANCELLED;
                    case DENIED, PENDING -> Answer.REFUSED;
                };
            }
        };
    }

    private Status await(String tenant, String runId, String agent, String requestedBy, Cancellation cancel, ApprovalHandler.Request r) {
        Instant now = clock.instant();
        String id = "apr_" + UUID.randomUUID().toString().replace("-", "").substring(0, 20);
        String args = SecretRedactor.global().redact(r.arguments() == null ? "{}" : Json.write(r.arguments()));
        if (args.length() > MAX_ARGUMENTS) args = args.substring(0, MAX_ARGUMENTS) + "…";
        Approval a = new Approval(id, tenant, runId, agent, r.tool(), args, r.sideEffect().name().toLowerCase(), r.reason(), Status.PENDING,
                requestedBy, now, now.plus(timeout), null, null, null);
        CompletableFuture<Status> decided = new CompletableFuture<>();
        waiting.put(id, decided);
        store.create(a);
        runs.status(runId, RunStatus.WAITING_APPROVAL);
        audit.record(tenant, "agent:" + agent, "approval.requested", id, Json.object().put("run", runId).put("tool", r.tool()));
        events.publish(runId, "approval_requested", Json.object().put("approvalId", id).put("tool", r.tool())
                .put("sideEffect", a.sideEffect()).put("reason", r.reason()).put("arguments", args).put("expiresAt", a.expiresAt().toString()));
        Status outcome = Status.DENIED;
        try {
            outcome = wait(tenant, id, a.expiresAt(), cancel, decided);
            return outcome;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            outcome = close(tenant, id, Status.CANCELLED);
            return outcome;
        } finally {
            waiting.remove(id);
            runs.status(runId, RunStatus.RUNNING);
            events.publish(runId, "approval_decided", Json.object().put("approvalId", id).put("status", outcome.value()));
        }
    }

    private Status wait(String tenant, String id, Instant expiresAt, Cancellation cancel, CompletableFuture<Status> decided)
            throws InterruptedException {
        while (true) {
            if (cancel.cancelled()) return close(tenant, id, Status.CANCELLED);
            Duration left = Duration.between(clock.instant(), expiresAt);
            if (left.isNegative() || left.isZero()) return close(tenant, id, Status.EXPIRED);
            try {
                return decided.get(Math.max(1, Math.min(poll.toMillis(), left.toMillis())), TimeUnit.MILLISECONDS);
            } catch (TimeoutException e) {
                // A person may have decided on another node.
                Status s = store.find(tenant, id).map(Approval::status).orElse(Status.CANCELLED);
                if (s != Status.PENDING) return s;
            } catch (ExecutionException e) {
                return Status.DENIED;
            }
        }
    }

    /** Ends a pending request with {@code status}; if someone decided first, their decision stands. */
    private Status close(String tenant, String id, Status status) {
        if (store.decide(tenant, id, status, null, null, clock.instant())) {
            audit.record(tenant, "system", "approval." + status.value(), id, null);
            return status;
        }
        return store.find(tenant, id).map(Approval::status).orElse(status);
    }

    /** A person's decision. Throws {@link NotAllowed} when it cannot be recorded. */
    public Approval decide(String tenant, String actor, String id, boolean approve, String note) {
        Approval a = store.find(tenant, id).orElseThrow(() -> new NotAllowed("no approval " + id, false));
        if (a.status() != Status.PENDING) throw new NotAllowed("approval " + id + " is already " + a.status().value(), true);
        if (!selfApproval && actor.equals(a.requestedBy())) {
            throw new NotAllowed("the person who started the run cannot approve its tool calls", false);
        }
        Status s = approve ? Status.APPROVED : Status.DENIED;
        String cleanNote = note == null || note.isBlank() ? null : SecretRedactor.global().redact(note.strip());
        if (cleanNote != null && cleanNote.length() > 2000) cleanNote = cleanNote.substring(0, 2000);
        if (!store.decide(tenant, id, s, actor, cleanNote, clock.instant())) {
            throw new NotAllowed("approval " + id + " was decided by someone else", true);
        }
        audit.record(tenant, actor, "approval." + s.value(), id, Json.object().put("run", a.runId()).put("tool", a.tool()));
        CompletableFuture<Status> f = waiting.get(id);
        if (f != null) f.complete(s);
        return store.find(tenant, id).orElseThrow();
    }

    public List<Approval> list(String tenant, Status status, int limit) {
        return store.list(tenant, status, limit);
    }

    public Optional<Approval> find(String tenant, String id) {
        return store.find(tenant, id);
    }

    /** Expires requests whose run is gone (for example after a restart), so the inbox does not fill with stale items. */
    @Scheduled(fixedDelayString = "${agents.approvals.sweep:PT1M}")
    public void sweep() {
        store.expire(clock.instant());
    }
}
