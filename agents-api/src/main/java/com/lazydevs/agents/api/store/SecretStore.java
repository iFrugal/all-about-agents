package com.lazydevs.agents.api.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

/**
 * Encrypted secrets per tenant. The store only keeps ciphertext; encryption and the key live in the server. Values
 * are written and used, never read back through the API.
 */
public interface SecretStore {

    /** {@code ciphertext} is opaque to the store; {@code keyId} names the key that made it. */
    record Secret(String name, String ciphertext, String keyId, String updatedBy, Timestamp updatedAt) {}

    void put(String tenant, Secret secret);

    Optional<Secret> find(String tenant, String name);

    /** Every secret of the tenant, by name. */
    List<Secret> list(String tenant);

    boolean delete(String tenant, String name);
}
