package com.lazydevs.agents.api.store;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * The approval inbox: tool calls that wait for a person. Scoped by tenant. A decision is recorded once: the first
 * of approve, deny, expiry or cancellation wins, so two nodes or two people can never both decide one request.
 */
public interface ApprovalStore {

    /** Lifecycle of a request. Stored as the lower-case name. */
    enum Status {
        PENDING, APPROVED, DENIED, EXPIRED, CANCELLED;

        public String value() {
            return name().toLowerCase();
        }

        public static Status of(String value) {
            return valueOf(value.toUpperCase());
        }
    }

    /** {@code arguments} is JSON with secrets already removed. */
    record Approval(String id, String tenant, String runId, String agent, String tool, String arguments, String sideEffect,
                    String reason, Status status, String requestedBy, Instant requestedAt, Instant expiresAt,
                    String decidedBy, Instant decidedAt, String note) {}

    void create(Approval pending);

    /**
     * Records a decision on a pending request. Returns false, changing nothing, when the request is missing or was
     * already decided.
     */
    boolean decide(String tenant, String id, Status decision, String actor, String note, Instant at);

    Optional<Approval> find(String tenant, String id);

    /** Newest first; {@code status} null means every status. */
    List<Approval> list(String tenant, Status status, int limit);

    /** Marks pending requests whose time ran out as expired; returns how many. */
    int expire(Instant now);
}
