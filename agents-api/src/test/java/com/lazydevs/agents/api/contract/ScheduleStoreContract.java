package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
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
        return new Schedule(tenant, name, "canary.yaml", "main", "0 0 * * * *", null, enabled, null, null, null, null);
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
    }

    @Test
    void anAttemptIsClaimedOncePerDueTimeAndNeverWhenOff() {
        ScheduleStore s = newStore();
        s.put(schedule("t1", "a", true));
        s.put(schedule("t1", "off", false));
        s.put(schedule("t2", "a", true));
        Instant due = Instant.parse("2026-03-01T06:00:00Z");
        assertThat(s.claim("t1", "a", due, due.plusSeconds(5))).isTrue();
        assertThat(s.claim("t1", "a", due, due.plusSeconds(6))).as("already taken").isFalse();
        assertThat(s.claim("t1", "off", due, due.plusSeconds(5))).isFalse();
        assertThat(s.claim("t1", "gone", due, due.plusSeconds(5))).isFalse();
        Schedule a = s.list("t1").getFirst();
        assertThat(a.lastRunAt().toInstant()).isEqualTo(due.plusSeconds(5));
        assertThat(a.lastOutcome()).isEqualTo("STARTED");
        assertThat(s.list("t2").getFirst().lastRunAt()).as("the other tenant's is untouched").isNull();
        s.finished("t1", "a", "FAILED", "no such file");
        assertThat(s.list("t1").getFirst()).extracting(Schedule::lastOutcome, Schedule::lastError).containsExactly("FAILED", "no such file");
        assertThat(s.claim("t1", "a", due.plusSeconds(3600), due.plusSeconds(3601))).as("the next time").isTrue();
        assertThat(s.list("t1").getFirst().lastError()).isNull();
    }

    @Test
    void newSettingsKeepWhatIsKnownAboutAttempts() {
        ScheduleStore s = newStore();
        s.put(schedule("t1", "a", true));
        Instant at = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        s.started("t1", "a", at);
        s.finished("t1", "a", "DROPPED", null);
        s.put(new Schedule("t1", "a", "other.yaml", "main", "0 0 6 * * *", null, true, Timestamp.from(at.plusSeconds(9)), null, null, null));
        Schedule a = s.list("t1").getFirst();
        assertThat(a.configPath()).isEqualTo("other.yaml");
        assertThat(a.countsFrom().toInstant()).isEqualTo(at.plusSeconds(9));
        assertThat(a.lastRunAt().toInstant()).isEqualTo(at);
        assertThat(a.lastOutcome()).isEqualTo("DROPPED");
    }

    @Test
    void anAlertRemembersItsDelivery() {
        ScheduleStore s = newStore();
        s.saveAlert(new Alert("al1", "t1", "nightly", "e1", "e0", "EXTERNAL", "pass rate fell", "{}", null, null, null));
        assertThat(s.alerts("t1", 1).getFirst().delivery()).isNull();
        s.delivered("t2", "al1", "SENT", null);
        assertThat(s.alerts("t1", 1).getFirst().delivery()).as("another tenant cannot change it").isNull();
        s.delivered("t1", "al1", "FAILED", "HTTP 503, tried 3 times");
        assertThat(s.alerts("t1", 1).getFirst()).extracting(Alert::delivery, Alert::deliveryDetail).containsExactly("FAILED", "HTTP 503, tried 3 times");
    }

    @Test
    void alertsNewestFirstPerTenant() throws Exception {
        ScheduleStore s = newStore();
        s.saveAlert(new Alert("al1", "t1", "nightly", "e1", "e0", "EXTERNAL", "pass rate fell", "{}", null, null, null));
        Thread.sleep(20);
        s.saveAlert(new Alert("al2", "t1", "nightly", "e2", "e0", "INTERNAL", "prompt changed", "{}", null, null, null));
        s.saveAlert(new Alert("al3", "t2", "nightly", "e3", "e0", "JUDGE", "judge moved", "{}", null, null, null));
        assertThat(s.alerts("t1", 10)).extracting(Alert::id).containsExactly("al2", "al1");
        assertThat(s.alerts("t1", 1)).hasSize(1);
        assertThat(s.alerts("t1", 10).getFirst().createdAt()).isNotNull();
    }
}
