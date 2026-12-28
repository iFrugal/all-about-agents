package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.UsageStore;

/** What every {@link UsageStore} must do: add to a tenant's day without losing concurrent additions. */
public abstract class UsageStoreContract {

    protected abstract UsageStore newStore();

    static final LocalDate DAY = LocalDate.of(2026, 12, 20);

    @Test
    void addsUpPerDayAndTenant() {
        UsageStore s = newStore();
        assertThat(s.find("t1", DAY)).isEmpty();
        s.add("t1", new UsageStore.Day(DAY, 1, 3, 0, 100, 20, 0.5, false));
        s.add("t1", new UsageStore.Day(DAY, 1, 2, 4, 50, 10, 0.25, true));
        s.add("t1", new UsageStore.Day(DAY.plusDays(1), 0, 1, 1, 5, 5, 0.0, false));
        s.add("t2", new UsageStore.Day(DAY, 9, 9, 9, 9, 9, 9, false));
        UsageStore.Day d = s.find("t1", DAY).orElseThrow();
        assertThat(d.runs()).isEqualTo(2);
        assertThat(d.caseRuns()).isEqualTo(5);
        assertThat(d.agentCalls()).isEqualTo(4);
        assertThat(d.inputTokens()).isEqualTo(150);
        assertThat(d.outputTokens()).isEqualTo(30);
        assertThat(d.costUsd()).isEqualTo(0.75);
        assertThat(d.costUnknown()).isTrue();
        s.add("t1", new UsageStore.Day(DAY, 0, 0, 1, 1, 1, 0.5, false));
        assertThat(s.find("t1", DAY).orElseThrow().costUnknown()).as("a later known cost does not complete the day").isTrue();
        assertThat(s.find("t1", DAY.plusDays(1)).orElseThrow().costUnknown()).isFalse();
        assertThat(s.since("t1", DAY).stream().map(UsageStore.Day::usageDay)).containsExactly(DAY.plusDays(1), DAY);
        assertThat(s.since("t1", DAY.plusDays(1))).hasSize(1);
    }

    @Test
    void concurrentAdditionsAreNotLost() throws Exception {
        UsageStore s = newStore();
        try (var pool = Executors.newFixedThreadPool(8)) {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                fs.add(pool.submit(() -> s.add("t1", new UsageStore.Day(DAY, 0, 1, 0, 1, 0, 0, false))));
            }
            for (Future<?> f : fs) f.get();
        }
        assertThat(s.find("t1", DAY).orElseThrow().caseRuns()).isEqualTo(40);
    }
}
