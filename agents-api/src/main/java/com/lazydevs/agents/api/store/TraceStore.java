package com.lazydevs.agents.api.store;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Trace;
import tools.jackson.databind.JsonNode;

/**
 * Traces produced elsewhere (OpenTelemetry, production sampling, platform agents). Contract for every
 * implementation: secrets are always removed before a trace is stored; personal data (emails, phones, cards, SSNs,
 * IBANs, IPs) is removed too unless agents.privacy.redact-pii is false; identity fields (case id, agent version,
 * model) are kept as sent; every query is scoped by tenant. {@code TraceStoreContract} checks this.
 */
public interface TraceStore {

    /** {@code inEval} is true when an eval run made the call; everything else is real use. */
    record Row(String id, String source, String externalId, String caseId, java.sql.Timestamp receivedAt, boolean inEval) {}

    /** Stores a redacted copy and returns the new trace id. */
    String save(String tenant, String source, String externalId, Trace t, JsonNode raw);

    /** Like {@link #save(String, String, String, Trace, JsonNode)}, and marks a call that an eval run made. */
    default String save(String tenant, String source, String externalId, Trace t, JsonNode raw, boolean inEval) {
        return save(tenant, source, externalId, t, raw);
    }

    Optional<Trace> find(String tenant, String id);

    /** By our trace id, or else the newest trace whose external id (for example an API request id) matches. */
    Optional<Trace> findAny(String tenant, String idOrExternalId);

    Optional<Trace> latest(String tenant, String source, String caseId);

    List<Trace> recent(String tenant, String source, int limit);

    /** Newest first; {@code source} null means every source. */
    List<Row> list(String tenant, String source, int limit);

    /** Like {@link #list(String, String, int)}; {@code inEval} true is only calls made by evals, false only real use, null both. */
    default List<Row> list(String tenant, String source, Boolean inEval, int limit) {
        return list(tenant, source, limit).stream().filter(r -> inEval == null || r.inEval() == inEval).toList();
    }

    /** Deletes traces older than the cutoff (retention). Returns how many were removed. */
    int purgeBefore(String tenant, Instant cutoff);

    /**
     * Production sampling: keeps a trace when a hash of its id falls under the rate, so retries of the same
     * trace get the same answer and the sample is not biased by arrival order.
     */
    static boolean sampled(String traceId, double rate) {
        if (rate >= 1) return true;
        if (rate <= 0 || traceId == null) return false;
        long h = Long.parseUnsignedLong(Json.sha256(traceId).substring(0, 15), 16);
        return (h % 1_000_000) < rate * 1_000_000;
    }
}
