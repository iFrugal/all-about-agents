package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.SecretStore;
import com.lazydevs.agents.api.store.SecretStore.Secret;

/** What every {@link SecretStore} must do: keep ciphertext exactly, replace on put, never mix tenants. */
public abstract class SecretStoreContract {

    protected abstract SecretStore newStore();

    @Test
    void keepsCiphertextAndReplacesIt() {
        SecretStore s = newStore();
        s.put("t1", new Secret("crm-token", "v1:AAAA", "k1", "alice", null));
        Secret got = s.find("t1", "crm-token").orElseThrow();
        assertThat(got.ciphertext()).isEqualTo("v1:AAAA");
        assertThat(got.keyId()).isEqualTo("k1");
        assertThat(got.updatedBy()).isEqualTo("alice");
        assertThat(got.updatedAt()).isNotNull();
        s.put("t1", new Secret("crm-token", "v1:BBBB", "k2", "bob", null));
        assertThat(s.find("t1", "crm-token").orElseThrow().ciphertext()).isEqualTo("v1:BBBB");
        s.put("t1", new Secret("a-first", "v1:CCCC", "k2", "bob", null));
        assertThat(s.list("t1")).extracting(Secret::name).containsExactly("a-first", "crm-token");
        assertThat(s.delete("t1", "a-first")).isTrue();
        assertThat(s.delete("t1", "a-first")).isFalse();
    }

    @Test
    void neverCrossesTenants() {
        SecretStore s = newStore();
        s.put("t1", new Secret("crm-token", "v1:AAAA", "k1", "alice", null));
        assertThat(s.find("t2", "crm-token")).isEmpty();
        assertThat(s.list("t2")).isEmpty();
        assertThat(s.delete("t2", "crm-token")).isFalse();
    }

    @Test
    void theServerCanReadEveryTenantsSecretsWithTheirTenant() {
        SecretStore s = newStore();
        s.put("all-1", new Secret("crm-token", "v1:AAAA", "k1", "alice", null));
        s.put("all-2", new Secret("crm-token", "v1:BBBB", "k1", "alice", null));
        assertThat(s.all()).filteredOn(o -> o.tenant().startsWith("all-")).extracting(o -> o.tenant() + " " + o.secret().ciphertext())
                .containsExactlyInAnyOrder("all-1 v1:AAAA", "all-2 v1:BBBB");
    }
}
