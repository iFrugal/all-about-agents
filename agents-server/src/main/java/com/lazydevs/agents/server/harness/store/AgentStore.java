package com.lazydevs.agents.server.harness.store;

import java.sql.Timestamp;
import java.util.List;
import java.util.Optional;

import com.lazydevs.agents.server.harness.AgentDefinition;

/**
 * Versioned agent definitions per tenant. Contract: a saved version is immutable (saving the same name and version
 * twice fails), the newest version wins when none is named, and every query is scoped by tenant.
 */
public interface AgentStore {

    /** Saves a new version; throws IllegalArgumentException when that name and version already exist. */
    void insert(String tenant, String actor, AgentDefinition def);

    /** The named version, or the newest one when {@code version} is null. */
    Optional<AgentDefinition> find(String tenant, String name, String version);

    record AgentRow(String name, String version, String kind, String createdBy, Timestamp createdAt) {}

    /** Every version, by name then newest first. */
    List<AgentRow> list(String tenant);
}
