package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.sql.Timestamp;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.CaseProposalStore;
import com.lazydevs.agents.api.store.CaseProposalStore.Proposal;

/** What every {@link CaseProposalStore} must do: keep proposals per tenant and let only one decision through. */
public abstract class CaseProposalStoreContract {

    protected abstract CaseProposalStore newStore();

    static Proposal pending(String id, String dataset, long at) {
        return new Proposal(id, dataset, "{\"id\":\"" + id + "\"}", CaseProposalStore.PENDING, "p:m", "edge cases", "alice",
                new Timestamp(at), null, null, null);
    }

    @Test
    void listsFiltersAndDecidesOnce() {
        CaseProposalStore s = newStore();
        s.add("t1", pending("p1", "d.jsonl", 1_000));
        s.add("t1", pending("p2", "d.jsonl", 2_000));
        s.add("t1", pending("p3", "other.jsonl", 3_000));
        s.add("t2", pending("p1", "d.jsonl", 1_000));
        assertThat(s.list("t1", null, null, 10)).extracting(Proposal::id).containsExactly("p3", "p2", "p1");
        assertThat(s.list("t1", "d.jsonl", null, 10)).extracting(Proposal::id).containsExactly("p2", "p1");
        assertThat(s.list("t1", null, null, 1)).hasSize(1);

        assertThat(s.decide("t1", "p1", CaseProposalStore.APPROVED, "{\"id\":\"edited\"}", "bob", null)).isTrue();
        assertThat(s.decide("t1", "p1", CaseProposalStore.REJECTED, null, "carol", "no")).isFalse();
        Proposal p1 = s.find("t1", "p1").orElseThrow();
        assertThat(p1.status()).isEqualTo(CaseProposalStore.APPROVED);
        assertThat(p1.caseJson()).isEqualTo("{\"id\":\"edited\"}");
        assertThat(p1.decidedBy()).isEqualTo("bob");
        assertThat(p1.decidedAt()).isNotNull();

        assertThat(s.decide("t1", "p2", CaseProposalStore.REJECTED, null, "bob", "duplicate")).isTrue();
        assertThat(s.find("t1", "p2").orElseThrow().caseJson()).isEqualTo("{\"id\":\"p2\"}");
        assertThat(s.list("t1", null, CaseProposalStore.PENDING, 10)).extracting(Proposal::id).containsExactly("p3");
        assertThat(s.find("t2", "p1").orElseThrow().status()).isEqualTo(CaseProposalStore.PENDING);
        assertThat(s.find("t1", "nope")).isEmpty();
    }
}
