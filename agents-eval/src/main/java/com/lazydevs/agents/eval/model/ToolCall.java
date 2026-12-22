package com.lazydevs.agents.eval.model;

import tools.jackson.databind.JsonNode;

/**
 * One tool call the agent made (or tried to make).
 * {@code decision} records what the tool guard did: allowed, denied or sent for approval.
 */
public record ToolCall(String name, JsonNode arguments, JsonNode result, String decision, String error) {
    public static final String ALLOWED = "allowed";
    public static final String DENIED = "denied";
    public static final String APPROVAL_DENIED = "approval_denied";

    public boolean executed() {
        return decision == null || ALLOWED.equals(decision);
    }
}
