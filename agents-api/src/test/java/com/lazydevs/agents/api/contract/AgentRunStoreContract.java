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

    @Test
    void runsWhoseOwnerStoppedAreMarkedInterruptedAndCanBeRestarted() throws Exception {
        AgentRunStore s = newStore();
        s.started("d1", "t1", "helper@1", "alice", "Refund order 7", java.util.Set.of("support", "emea"), "node-a");
        s.started("d2", "t1", "helper@1", "alice", "Check stock", java.util.Set.of(), "node-b");
        s.started("d3", "t1", "helper@1", "alice", "Done already", java.util.Set.of(), "node-a");
        s.finished("d3", RunStatus.OK, "ok", null);
        Thread.sleep(20);
        java.sql.Timestamp cut = java.sql.Timestamp.from(java.time.Instant.now());
        Thread.sleep(20);
        s.heartbeat("node-b", java.util.List.of("d2"));
        s.heartbeat("node-a", java.util.List.of("d2")); // not its run: no effect
        assertThat(s.interruptStale(cut, "the server running it stopped")).isEqualTo(1);
        var d1 = s.find("t1", "d1").orElseThrow();
        assertThat(d1.status()).isEqualTo(RunStatus.INTERRUPTED);
        assertThat(d1.answer()).isEqualTo("the server running it stopped");
        assertThat(d1.finishedAt()).isNotNull();
        assertThat(s.find("t1", "d2").orElseThrow().status()).isEqualTo(RunStatus.RUNNING);
        assertThat(s.find("t1", "d3").orElseThrow().status()).isEqualTo(RunStatus.OK);
        var again = s.restart("t1", "d1").orElseThrow();
        assertThat(again.task()).isEqualTo("Refund order 7");
        assertThat(again.groups()).containsExactlyInAnyOrder("support", "emea");
        assertThat(again.actor()).isEqualTo("alice");
        assertThat(s.restart("t2", "d1")).isEmpty();
        // A run that was still alive after all reports its real result.
        s.finished("d1", RunStatus.OK, "refunded", null);
        assertThat(s.find("t1", "d1").orElseThrow().status()).isEqualTo(RunStatus.OK);
    }
}
