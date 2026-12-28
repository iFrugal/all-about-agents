package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;
import java.time.Instant;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.JudgeCheckStore;
import com.lazydevs.agents.api.store.JudgeCheckStore.Check;

/** What every {@link JudgeCheckStore} must do: keep checks per tenant, keep the last run across a replace, list enabled ones. */
public abstract class JudgeCheckStoreContract {

    protected abstract JudgeCheckStore newStore();

    static final Timestamp FROM = Timestamp.from(Instant.parse("2026-12-01T08:00:00Z"));

    static Check check(String tenant, String name, boolean enabled) {
        return new Check(tenant, name, "suite.yaml", "helpful", "0 0 3 * * *", null, 0.1, enabled, null, FROM, null, null, null);
    }

    @Test
    void keepsChecksAndTheirLastRun() {
        JudgeCheckStore s = newStore();
        s.put(check("t1", "nightly", true));
        s.put(check("t1", "paused", false));
        s.put(check("t2", "nightly", true));
        Check c = s.find("t1", "nightly").orElseThrow();
        assertThat(c.createdAt()).isNotNull();
        assertThat(c.countsFrom()).isEqualTo(FROM);
        assertThat(c.lastRunAt()).isNull();
        assertThat(c.lastKappa()).isNull();

        Timestamp at = new Timestamp(1_700_000_000_000L);
        s.started("t1", "nightly", at.toInstant());
        s.finished("t1", "nightly", 0.81, null);
        s.put(new Check("t1", "nightly", "other.yaml", "helpful", "0 0 4 * * *", "https://hooks.example.com/x", 0.2, true, null, null, null, null, null));
        c = s.find("t1", "nightly").orElseThrow();
        assertThat(c.configPath()).isEqualTo("other.yaml");
        assertThat(c.maxDrop()).isEqualTo(0.2);
        assertThat(c.lastRunAt()).isEqualTo(at);
        assertThat(c.lastKappa()).isEqualTo(0.81);

        s.finished("t1", "nightly", null, "no labeled items");
        assertThat(s.find("t1", "nightly").orElseThrow().lastError()).isEqualTo("no labeled items");
        assertThat(s.find("t1", "nightly").orElseThrow().lastKappa()).isNull();

        assertThat(s.list("t1")).extracting(Check::name).containsExactly("nightly", "paused");
        assertThat(s.enabled()).extracting(x -> x.tenant() + "/" + x.name()).containsExactly("t1/nightly", "t2/nightly");
        assertThat(s.delete("t1", "paused")).isTrue();
        assertThat(s.delete("t1", "paused")).isFalse();
        assertThat(s.find("t3", "nightly")).isEmpty();
    }

    @Test
    void aCronTimeIsClaimedOnceAndNotForACheckThatIsOff() {
        JudgeCheckStore s = newStore();
        s.put(check("t1", "nightly", true));
        s.put(check("t1", "paused", false));
        s.put(check("t2", "nightly", true));
        Instant due = Instant.parse("2026-12-02T03:00:00Z"), at = Instant.parse("2026-12-02T03:00:20Z");
        assertThat(s.claim("t1", "nightly", due, at)).isTrue();
        assertThat(s.claim("t1", "nightly", due, at.plusSeconds(30))).isFalse();
        assertThat(s.claim("t1", "paused", due, at)).isFalse();
        assertThat(s.claim("t1", "none", due, at)).isFalse();
        assertThat(s.find("t1", "nightly").orElseThrow().lastRunAt().toInstant()).isEqualTo(at);
        assertThat(s.find("t2", "nightly").orElseThrow().lastRunAt()).isNull();

        // A new attempt clears how the one before it ended.
        s.finished("t1", "nightly", 0.9, null);
        assertThat(s.claim("t1", "nightly", due.plusSeconds(86_400), at.plusSeconds(86_400))).isTrue();
        assertThat(s.find("t1", "nightly").orElseThrow().lastKappa()).isNull();
        s.finished("t1", "nightly", null, "the judge is down");
        s.started("t1", "nightly", at.plusSeconds(90_000));
        assertThat(s.find("t1", "nightly").orElseThrow().lastError()).isNull();
        assertThat(s.claim("t1", "nightly", at.plusSeconds(89_000), at.plusSeconds(90_010))).as("started by hand after it was due").isFalse();
    }
}
