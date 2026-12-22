package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.ApprovalStore;
import com.lazydevs.agents.api.store.ApprovalStore.Approval;
import com.lazydevs.agents.api.store.ApprovalStore.Status;

/** What every {@link ApprovalStore} must do: one decision per request, first wins, and never across tenants. */
public abstract class ApprovalStoreContract {

    protected abstract ApprovalStore newStore();

    static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    static Approval pending(String id, String tenant, Instant requestedAt, Instant expiresAt) {
        return new Approval(id, tenant, "ar_1", "helper@1", "refund", "{\"amount\":40}", "irreversible", "needs approval", Status.PENDING,
                "alice", requestedAt, expiresAt, null, null, null);
    }

    @Test
    void storesAndDecidesOnce() {
        ApprovalStore s = newStore();
        s.create(pending("a1", "t1", NOW, NOW.plusSeconds(600)));
        Approval a = s.find("t1", "a1").orElseThrow();
        assertThat(a.status()).isEqualTo(Status.PENDING);
        assertThat(a.arguments()).isEqualTo("{\"amount\":40}");
        assertThat(a.requestedAt()).isEqualTo(NOW);

        assertThat(s.decide("t1", "a1", Status.APPROVED, "bob", "looks right", NOW.plusSeconds(5))).isTrue();
        assertThat(s.decide("t1", "a1", Status.DENIED, "carol", null, NOW.plusSeconds(6))).as("already decided").isFalse();
        Approval d = s.find("t1", "a1").orElseThrow();
        assertThat(d.status()).isEqualTo(Status.APPROVED);
        assertThat(d.decidedBy()).isEqualTo("bob");
        assertThat(d.note()).isEqualTo("looks right");
        assertThat(d.decidedAt()).isEqualTo(NOW.plusSeconds(5));
    }

    @Test
    void neverCrossesTenants() {
        ApprovalStore s = newStore();
        s.create(pending("a1", "t1", NOW, NOW.plusSeconds(600)));
        assertThat(s.find("t2", "a1")).isEmpty();
        assertThat(s.list("t2", null, 10)).isEmpty();
        assertThat(s.decide("t2", "a1", Status.APPROVED, "mallory", null, NOW)).isFalse();
        assertThat(s.find("t1", "a1").orElseThrow().status()).isEqualTo(Status.PENDING);
    }

    @Test
    void listsNewestFirstByStatus() {
        ApprovalStore s = newStore();
        s.create(pending("a1", "t1", NOW, NOW.plusSeconds(600)));
        s.create(pending("a2", "t1", NOW.plusSeconds(1), NOW.plusSeconds(600)));
        s.create(pending("a3", "t1", NOW.plusSeconds(2), NOW.plusSeconds(600)));
        s.decide("t1", "a2", Status.DENIED, "bob", null, NOW.plusSeconds(3));
        assertThat(s.list("t1", Status.PENDING, 10)).extracting(Approval::id).containsExactly("a3", "a1");
        assertThat(s.list("t1", null, 10)).extracting(Approval::id).containsExactly("a3", "a2", "a1");
        assertThat(s.list("t1", null, 1)).hasSize(1);
    }

    @Test
    void expiresOnlyPendingRequestsPastTheirTime() {
        ApprovalStore s = newStore();
        s.create(pending("old", "t1", NOW.minusSeconds(100), NOW.minusSeconds(10)));
        s.create(pending("decided", "t1", NOW.minusSeconds(100), NOW.minusSeconds(10)));
        s.decide("t1", "decided", Status.APPROVED, "bob", null, NOW.minusSeconds(50));
        s.create(pending("fresh", "t1", NOW, NOW.plusSeconds(600)));
        assertThat(s.expire(NOW)).isEqualTo(1);
        assertThat(s.find("t1", "old").orElseThrow().status()).isEqualTo(Status.EXPIRED);
        assertThat(s.find("t1", "decided").orElseThrow().status()).isEqualTo(Status.APPROVED);
        assertThat(s.find("t1", "fresh").orElseThrow().status()).isEqualTo(Status.PENDING);
    }

    @Test
    void concurrentDecisionsHaveExactlyOneWinner() throws Exception {
        ApprovalStore s = newStore();
        s.create(pending("race", "t1", NOW, NOW.plusSeconds(600)));
        List<Future<Boolean>> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 16; i++) {
                Status st = i % 2 == 0 ? Status.APPROVED : Status.DENIED;
                String who = "user" + i;
                results.add(pool.submit(() -> s.decide("t1", "race", st, who, null, NOW)));
            }
        }
        long winners = 0;
        for (var f : results) if (f.get()) winners++;
        assertThat(winners).isEqualTo(1);
    }
}
