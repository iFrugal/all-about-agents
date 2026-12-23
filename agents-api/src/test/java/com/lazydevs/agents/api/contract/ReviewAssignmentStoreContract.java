package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.ReviewAssignmentStore;

/** What every {@link ReviewAssignmentStore} must do: assign once, list in order, never mix tenants. */
public abstract class ReviewAssignmentStoreContract {

    protected abstract ReviewAssignmentStore newStore();

    @Test
    void assignsOnceAndListsInOrder() {
        ReviewAssignmentStore s = newStore();
        assertThat(s.assign("t1", "rv_1", "alice", "lead")).isTrue();
        assertThat(s.assign("t1", "rv_1", "alice", "lead")).isFalse();
        s.assign("t1", "rv_2", "alice", "lead");
        s.assign("t1", "rv_1", "bob", "lead");
        s.assign("t2", "rv_9", "alice", "lead");
        assertThat(s.forReviewer("t1", "alice", 10)).containsExactly("rv_1", "rv_2");
        assertThat(s.forReviewer("t1", "alice", 1)).containsExactly("rv_1");
        assertThat(s.forItems("t1", List.of("rv_1", "rv_2", "rv_3"))).containsOnlyKeys("rv_1", "rv_2");
        assertThat(s.forItems("t1", List.of("rv_1")).get("rv_1")).containsExactly("alice", "bob");
        assertThat(s.forItems("t1", List.of())).isEmpty();
        assertThat(s.load("t1")).containsEntry("alice", 2).containsEntry("bob", 1).hasSize(2);
        assertThat(s.forReviewer("t2", "bob", 10)).isEmpty();
    }
}
