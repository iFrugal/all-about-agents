package com.lazydevs.agents.api.store;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Usage per tenant per day (UTC). Adding is atomic: concurrent calls never lose a count. */
public interface UsageStore {

    /** {@code runs} are eval runs, {@code caseRuns} the cases they ran, {@code agentCalls} calls to agents outside evals. */
    record Day(LocalDate usageDay, int runs, int caseRuns, int agentCalls, long inputTokens, long outputTokens, double costUsd) {
        public static Day empty(LocalDate day) {
            return new Day(day, 0, 0, 0, 0, 0, 0);
        }
    }

    /** Adds every count of {@code more} to the tenant's day of the same date. */
    void add(String tenant, Day more);

    Optional<Day> find(String tenant, LocalDate day);

    /** Days from {@code from} on, newest first. */
    List<Day> since(String tenant, LocalDate from);
}
