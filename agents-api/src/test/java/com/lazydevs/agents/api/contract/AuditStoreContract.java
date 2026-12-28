package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.AuditStore;

/** What every {@link AuditStore} must do: one unbroken hash chain per tenant, even with concurrent writers. */
public abstract class AuditStoreContract {

    protected abstract AuditStore newStore();

    static void assertChained(List<AuditStore.Entry> chain, String tenant) {
        String prev = AuditStore.GENESIS;
        for (AuditStore.Entry e : chain) {
            assertThat(e.prevHash()).isEqualTo(prev);
            assertThat(e.hash()).isEqualTo(AuditStore.hash(prev, tenant, e.actor(), e.action(), e.target(), e.detailJson()));
            prev = e.hash();
        }
    }

    @Test
    void chainsEntriesPerTenant() {
        AuditStore s = newStore();
        s.append("t1", "alice", "key.create", "k1", "{\"role\":\"EDITOR\"}");
        s.append("t2", "bob", "key.create", "k9", null);
        s.append("t1", "alice", "key.revoke", "k1", null);
        assertThat(s.chain("t1")).extracting(AuditStore.Entry::action).containsExactly("key.create", "key.revoke");
        assertThat(s.recent("t1", 10)).extracting(AuditStore.Entry::action).containsExactly("key.revoke", "key.create");
        assertThat(s.recent("t1", 1)).hasSize(1);
        assertChained(s.chain("t1"), "t1");
        assertChained(s.chain("t2"), "t2");
        assertThat(s.chain("t1").getFirst().detailJson()).isEqualTo("{\"role\":\"EDITOR\"}");
    }

    @Test
    void concurrentAppendsKeepOneChain() throws Exception {
        AuditStore s = newStore();
        try (var pool = Executors.newFixedThreadPool(24)) {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < 240; i++) {
                int n = i;
                fs.add(pool.submit(() -> s.append("t1", "a" + n, "act", "x", null)));
            }
            for (Future<?> f : fs) f.get();
        }
        List<AuditStore.Entry> chain = s.chain("t1");
        assertThat(chain).hasSize(240);
        assertChained(chain, "t1");
    }
}
