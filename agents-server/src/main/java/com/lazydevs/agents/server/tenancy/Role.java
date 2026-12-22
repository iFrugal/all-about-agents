package com.lazydevs.agents.server.tenancy;

/** Roles in increasing order of power. A role can do everything the roles below it can. */
public enum Role {
    /** Read results and reports. */
    VIEWER,
    /** Label traces in the review queue. */
    REVIEWER,
    /** Run experiments, ingest traces, manage datasets, baselines and schedules. */
    EDITOR,
    /** Manage API keys and see the audit trail. */
    ADMIN;

    public boolean covers(Role needed) {
        return compareTo(needed) >= 0;
    }
}
