package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.store.ApiKeyStore;

/** What every {@link ApiKeyStore} must do: find keys by hash only while active, and never revoke across tenants. */
public abstract class ApiKeyStoreContract {

    protected abstract ApiKeyStore newStore();

    static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @Test
    void findsTouchesAndRevokes() {
        ApiKeyStore s = newStore();
        s.create("k1", "t1", "ci", "EDITOR", "hash1", "aag_abc123");
        s.create("k2", "t1", "viewer", "VIEWER", "hash2", "aag_def456");
        ApiKeyStore.Key k = s.findActive("hash1").orElseThrow();
        assertThat(k.tenant()).isEqualTo("t1");
        assertThat(k.role()).isEqualTo("EDITOR");
        assertThat(k.lastUsedAt()).isNull();
        s.touch("k1", NOW);
        assertThat(s.list("t1")).extracting(ApiKeyStore.Key::id).containsExactly("k1", "k2");
        assertThat(s.list("t1").getFirst().lastUsedAt().toInstant()).isEqualTo(NOW);

        assertThat(s.revoke("t2", "k1", NOW)).as("other tenant").isFalse();
        assertThat(s.findActive("hash1")).isPresent();
        assertThat(s.revoke("t1", "k1", NOW)).isTrue();
        assertThat(s.revoke("t1", "k1", NOW)).as("already revoked").isFalse();
        assertThat(s.findActive("hash1")).isEmpty();
        assertThat(s.list("t1").getFirst().revokedAt()).isNotNull();
        assertThat(s.list("t2")).isEmpty();
        assertThat(s.findActive("nope")).isEmpty();
    }
}
