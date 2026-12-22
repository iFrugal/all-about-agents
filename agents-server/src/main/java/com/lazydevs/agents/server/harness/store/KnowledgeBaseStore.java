package com.lazydevs.agents.server.harness.store;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import tools.jackson.databind.JsonNode;

/** Knowledge base definitions (not their content): which source to load, with what options and access groups. */
public interface KnowledgeBaseStore {

    record KbRecord(String name, String sourceType, JsonNode sourceOptions, Set<String> access) {}

    /** Creates or replaces the definition. */
    void put(String tenant, KbRecord kb);

    Optional<KbRecord> find(String tenant, String name);

    List<KbRecord> list(String tenant);
}
