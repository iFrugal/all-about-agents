package dev.agentrel.harness.kb;

import java.util.Set;

/** A source document before chunking, from any {@link KbSource}. */
public record Document(String id, String title, String text, Set<String> access, String version) {}
