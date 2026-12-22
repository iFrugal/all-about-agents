package com.lazydevs.agents.api.store;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/** Usage per tenant per day (UTC). Adding is atomic: concurrent calls never lose a count. */
public interface UsageStore {

    record Day(LocalDate usageDay, int runs, int caseRuns, long inputTokens, long outputTokens, double costUsd) {
        public static Day empty(LocalDate day) {
            return new Day(day, 0, 0, 0, 0, 0);
        }
    }

    void add(String tenant, LocalDate day, int runs, int caseRuns, long inputTokens, long outputTokens, double costUsd);

    Optional<Day> find(String tenant, LocalDate day);

    /** Days from {@code from} on, newest first. */
    List<Day> since(String tenant, LocalDate from);
}
