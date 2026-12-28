package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.ReleaseStore;
import com.lazydevs.agents.api.store.ReleaseStore.Action;
import com.lazydevs.agents.api.store.ReleaseStore.Release;

/** What every {@link ReleaseStore} must do: the newest release is live, history is kept, tenants never mix. */
public abstract class ReleaseStoreContract {

    protected abstract ReleaseStore newStore();

    @Test
    void newestReleaseIsLive() {
        ReleaseStore s = newStore();
        assertThat(s.live("t1", "triage")).isEmpty();
        Release first = s.record("t1", "triage", "1", Action.PUBLISH, "exp_1", "alice", null);
        assertThat(first.version()).isEqualTo("1");
        assertThat(first.createdAt()).isNotNull();
        s.record("t1", "triage", "2", Action.PUBLISH, "exp_2", "alice", null);
        s.record("t1", "triage", "1", Action.ROLLBACK, null, "bob", "v2 misroutes refunds");
        s.record("t1", "helper", "7", Action.FORCE, null, "admin", "hotfix");
        Release live = s.live("t1", "triage").orElseThrow();
        assertThat(live.version()).isEqualTo("1");
        assertThat(live.action()).isEqualTo(Action.ROLLBACK);
        assertThat(live.note()).isEqualTo("v2 misroutes refunds");
        assertThat(s.history("t1", "triage", 10)).extracting(Release::version).containsExactly("1", "2", "1");
        assertThat(s.history("t1", "triage", 1)).hasSize(1);
        assertThat(s.history("t1", "triage", 10).get(1).experimentId()).isEqualTo("exp_2");
        assertThat(s.liveVersions("t1")).isEqualTo(Map.of("triage", "1", "helper", "7"));
    }

    @Test
    void neverCrossesTenants() {
        ReleaseStore s = newStore();
        s.record("t1", "triage", "1", Action.PUBLISH, "exp_1", "alice", null);
        assertThat(s.live("t2", "triage")).isEmpty();
        assertThat(s.history("t2", "triage", 10)).isEmpty();
        assertThat(s.liveVersions("t2")).isEmpty();
    }
}
