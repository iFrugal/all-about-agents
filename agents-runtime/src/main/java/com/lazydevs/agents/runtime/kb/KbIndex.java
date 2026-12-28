package com.lazydevs.agents.runtime.kb;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.lazydevs.agents.eval.model.SecurityEvent;

/**
 * A searchable knowledge base. Contract for every implementation: access control is applied before ranking, so a
 * chunk the caller's groups may not see is never returned or scored; documents whose version is unchanged are not
 * re-indexed. Retrieved text is untrusted: agents receive it spotlighted, never as instructions.
 */
public interface KbIndex {

    /** BM25 (keyword), VECTOR (embedding similarity) or HYBRID (both, fused). */
    enum Mode { BM25, VECTOR, HYBRID }

    /** A hit, with the rank it had in each retriever that found it. */
    record Result(Chunk chunk, double score, Map<String, Integer> ranks) {}

    String name();

    /** Indexes new documents from a source; returns how many were added. */
    int ingest(KbSource source) throws IOException;

    /** Number of indexed chunks. */
    int size();

    List<Result> search(String query, int k, Mode mode, Set<String> groups);

    /**
     * Whether passages are limited to access groups and the caller holds none of those groups, so that an empty answer
     * can be explained. Says nothing about what the passages are. An index that cannot tell answers false.
     */
    default boolean limitedFor(Set<String> groups) {
        return false;
    }

    /** The notice for {@link #limitedFor}: it names no group, title or content. */
    default SecurityEvent limitedNotice() {
        return new SecurityEvent(SecurityEvent.KB_ACCESS_LIMITED, "low", "knowledge base " + name()
                + " has passages limited to access groups, and this call was made without any of those groups, so they were left out", null);
    }
}
