package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Which saved version of each agent is live. Callers that name no version get the live one. Every change is a new
 * row, so the history shows who published or rolled back what, and on which eval run. Scoped by tenant.
 */
public interface ReleaseStore {

    /** How a version became live. Stored as the lower-case name. */
    enum Action {
        /** Passed the release gate on an eval run of this exact version. */
        PUBLISH,
        /** Made live again; only a version that was published before. */
        ROLLBACK,
        /** Published by an administrator without the gate, with a reason. */
        FORCE;

        public String value() {
            return name().toLowerCase(Locale.ROOT);
        }

        public static Action of(String value) {
            return valueOf(value.toUpperCase(Locale.ROOT));
        }
    }

    record Release(long seq, String agent, String version, Action action, String experimentId, String actor, String note,
                   Timestamp createdAt) {}

    /** Makes {@code version} the live version of {@code agent}. */
    Release record(String tenant, String agent, String version, Action action, String experimentId, String actor, String note);

    /** The newest release of the agent, which is the live one. */
    Optional<Release> live(String tenant, String agent);

    /** Live version per agent, for every agent of the tenant that has one. */
    Map<String, String> liveVersions(String tenant);

    /** Newest first. */
    List<Release> history(String tenant, String agent, int limit);
}
