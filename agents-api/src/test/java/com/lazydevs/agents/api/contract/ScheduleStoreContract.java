package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.ScheduleStore;
import com.lazydevs.agents.api.store.ScheduleStore.Alert;
import com.lazydevs.agents.api.store.ScheduleStore.Schedule;

/** What every {@link ScheduleStore} must do: one schedule per tenant and name, and the scheduler sees every tenant. */
public abstract class ScheduleStoreContract {

    protected abstract ScheduleStore newStore();

    static Schedule schedule(String tenant, String name, boolean enabled) {
        return new Schedule(tenant, name, "canary.yaml", "main", "0 0 * * * *", null, enabled, null);
    }

    @Test
    void putReplacesAndEnabledSpansTenants() {
        ScheduleStore s = newStore();
        s.put(schedule("t1", "b", true));
        s.put(schedule("t1", "a", true));
        s.put(schedule("t1", "a", false));
        s.put(schedule("t2", "c", true));
        assertThat(s.list("t1")).extracting(Schedule::name).containsExactly("a", "b");
        assertThat(s.list("t1").getFirst().enabled()).isFalse();
        assertThat(s.enabled()).extracting(x -> x.tenant() + "/" + x.name()).containsExactlyInAnyOrder("t1/b", "t2/c");

        Instant at = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        s.ran("t1", "b", at);
        assertThat(s.list("t1").get(1).lastRunAt().toInstant()).isEqualTo(at);
        assertThat(s.list("t2").getFirst().lastRunAt()).isNull();
    }

    @Test
    void alertsNewestFirstPerTenant() throws Exception {
        ScheduleStore s = newStore();
        s.saveAlert(new Alert("al1", "t1", "nightly", "e1", "e0", "EXTERNAL", "pass rate fell", "{}", null));
        Thread.sleep(20);
        s.saveAlert(new Alert("al2", "t1", "nightly", "e2", "e0", "INTERNAL", "prompt changed", "{}", null));
        s.saveAlert(new Alert("al3", "t2", "nightly", "e3", "e0", "JUDGE", "judge moved", "{}", null));
        assertThat(s.alerts("t1", 10)).extracting(Alert::id).containsExactly("al2", "al1");
        assertThat(s.alerts("t1", 1)).hasSize(1);
        assertThat(s.alerts("t1", 10).getFirst().createdAt()).isNotNull();
    }
}
