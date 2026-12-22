package com.lazydevs.agents.api.contract;

import com.lazydevs.agents.runtime.agentic.RunStatus;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.AgentRunStore;

/** What every {@link AgentRunStore} must do: track status until the run finishes, and never cross tenants. */
public abstract class AgentRunStoreContract {

    protected abstract AgentRunStore newStore();

    @Test
    void tracksStatusUntilFinished() {
        AgentRunStore s = newStore();
        s.started("r1", "t1", "helper@1", "alice");
        assertThat(s.find("t1", "r1").orElseThrow().status()).isEqualTo(RunStatus.RUNNING);
        s.status("r1", RunStatus.WAITING_APPROVAL);
        assertThat(s.find("t1", "r1").orElseThrow().status()).isEqualTo(RunStatus.WAITING_APPROVAL);
        s.status("r1", RunStatus.RUNNING);
        s.finished("r1", RunStatus.OK, "done", "tr_1");
        var done = s.find("t1", "r1").orElseThrow();
        assertThat(done.status()).isEqualTo(RunStatus.OK);
        assertThat(done.finishedAt()).isNotNull();
        s.status("r1", RunStatus.RUNNING);
        assertThat(s.find("t1", "r1").orElseThrow().status()).as("a finished run keeps its result").isEqualTo(RunStatus.OK);
    }

    @Test
    void listsByAgentNameWithoutCrossingTenants() {
        AgentRunStore s = newStore();
        s.started("r1", "t1", "helper@1", "alice");
        s.started("r2", "t1", "helper@2", "alice");
        s.started("r3", "t1", "helper_x@1", "alice");
        s.started("r4", "t2", "helper@1", "bob");
        assertThat(s.list("t1", "helper", 10)).extracting(AgentRunStore.RunState::id).containsExactlyInAnyOrder("r1", "r2");
        assertThat(s.list("t1", null, 10)).hasSize(3);
        assertThat(s.find("t2", "r1")).isEmpty();
    }
}
