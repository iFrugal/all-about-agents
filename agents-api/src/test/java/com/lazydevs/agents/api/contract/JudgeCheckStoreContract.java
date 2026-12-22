package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.JudgeCheckStore;
import com.lazydevs.agents.api.store.JudgeCheckStore.Check;

/** What every {@link JudgeCheckStore} must do: keep checks per tenant, keep the last run across a replace, list enabled ones. */
public abstract class JudgeCheckStoreContract {

    protected abstract JudgeCheckStore newStore();

    static Check check(String tenant, String name, boolean enabled) {
        return new Check(tenant, name, "suite.yaml", "helpful", "0 0 3 * * *", null, 0.1, enabled, null, null, null, null);
    }

    @Test
    void keepsChecksAndTheirLastRun() {
        JudgeCheckStore s = newStore();
        s.put(check("t1", "nightly", true));
        s.put(check("t1", "paused", false));
        s.put(check("t2", "nightly", true));
        Check c = s.find("t1", "nightly").orElseThrow();
        assertThat(c.createdAt()).isNotNull();
        assertThat(c.lastRunAt()).isNull();
        assertThat(c.lastKappa()).isNull();

        Timestamp at = new Timestamp(1_700_000_000_000L);
        s.ran("t1", "nightly", at, 0.81, null);
        s.put(new Check("t1", "nightly", "other.yaml", "helpful", "0 0 4 * * *", "https://hooks.example.com/x", 0.2, true, null, null, null, null));
        c = s.find("t1", "nightly").orElseThrow();
        assertThat(c.configPath()).isEqualTo("other.yaml");
        assertThat(c.maxDrop()).isEqualTo(0.2);
        assertThat(c.lastRunAt()).isEqualTo(at);
        assertThat(c.lastKappa()).isEqualTo(0.81);

        s.ran("t1", "nightly", at, null, "no labeled items");
        assertThat(s.find("t1", "nightly").orElseThrow().lastError()).isEqualTo("no labeled items");
        assertThat(s.find("t1", "nightly").orElseThrow().lastKappa()).isNull();

        assertThat(s.list("t1")).extracting(Check::name).containsExactly("nightly", "paused");
        assertThat(s.enabled()).extracting(x -> x.tenant() + "/" + x.name()).containsExactly("t1/nightly", "t2/nightly");
        assertThat(s.delete("t1", "paused")).isTrue();
        assertThat(s.delete("t1", "paused")).isFalse();
        assertThat(s.find("t3", "nightly")).isEmpty();
    }
}
