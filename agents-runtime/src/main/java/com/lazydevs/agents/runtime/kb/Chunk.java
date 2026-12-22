package com.lazydevs.agents.runtime.kb;

import java.util.Set;

/** A retrievable passage. {@code access} lists the groups that may see it; empty means everyone in the tenant. */
public record Chunk(String id, String docId, String title, String text, Set<String> access) {
    public Chunk {
        access = access == null ? Set.of() : Set.copyOf(access);
    }

    public boolean visibleTo(Set<String> groups) {
        return access.isEmpty() || access.stream().anyMatch(groups::contains);
    }
}
