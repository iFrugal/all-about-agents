package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** API keys. Only a hash of a key is stored, and the first characters to recognise it by. */
public interface ApiKeyStore {

    /** {@code role} is the role's name, such as EDITOR. */
    record Key(String id, String tenant, String name, String role, String prefix, Timestamp createdAt, Timestamp revokedAt, Timestamp lastUsedAt) {}

    void create(String id, String tenant, String name, String role, String keyHash, String prefix);

    /** The key with this hash, if it is not revoked. */
    Optional<Key> findActive(String keyHash);

    void touch(String id, Instant at);

    /** False when there is no such active key in the tenant. */
    boolean revoke(String tenant, String id, Instant at);

    /** Oldest first. */
    List<Key> list(String tenant);
}
