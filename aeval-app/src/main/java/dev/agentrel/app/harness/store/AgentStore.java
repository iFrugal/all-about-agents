package dev.agentrel.app.harness.store;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import dev.agentrel.app.harness.AgentDefinition;

/**
 * Versioned agent definitions per tenant. Contract: a saved version is immutable (saving the same name and version
 * twice fails), the newest version wins when none is named, and every query is scoped by tenant.
 */
public interface AgentStore {

    /** Saves a new version; throws IllegalArgumentException when that name and version already exist. */
    void insert(String tenant, String actor, AgentDefinition def);

    /** The named version, or the newest one when {@code version} is null. */
    Optional<AgentDefinition> find(String tenant, String name, String version);

    /** Every version, by name then newest first: name, version, kind, created_by, created_at. */
    List<Map<String, Object>> list(String tenant);
}
