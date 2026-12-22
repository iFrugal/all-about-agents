package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * Suggested dataset cases waiting for a person. A generated case never enters a dataset by itself: it stays here as
 * pending until someone approves it (it is then appended to the dataset) or rejects it.
 */
public interface CaseProposalStore {

    String PENDING = "pending";
    String APPROVED = "approved";
    String REJECTED = "rejected";

    /** {@code caseJson} is the proposed case as JSON text; {@code source} says where it came from (e.g. the generator model). */
    record Proposal(String id, String dataset, String caseJson, String status, String source, String guidance, String actor,
                    Timestamp createdAt, String decidedBy, Timestamp decidedAt, String note) {}

    void add(String tenant, Proposal p);

    Optional<Proposal> find(String tenant, String id);

    /** Newest first. {@code dataset} and {@code status} are optional filters. */
    List<Proposal> list(String tenant, String dataset, String status, int limit);

    /**
     * Moves a pending proposal to {@code status}, recording who decided and the case as finally approved. Returns false
     * when the proposal is not pending any more, so two people cannot both approve it.
     */
    boolean decide(String tenant, String id, String status, String caseJson, String decidedBy, String note);
}
