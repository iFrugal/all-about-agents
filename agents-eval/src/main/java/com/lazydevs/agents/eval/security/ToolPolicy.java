package com.lazydevs.agents.eval.security;

import java.util.Set;

import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;

/**
 * Least-privilege declaration for one tool (OWASP ASI02 tool misuse, ASI03 privilege abuse).
 *
 * @param argsSchema     JSON Schema the arguments must satisfy; extra properties should be disallowed
 * @param resultTrusted  false when the tool returns free text written by third parties (reviews, emails,
 *                       web pages). Such results are wrapped as untrusted and taint the run.
 * @param maxCallsPerRun budget against loops and runaway agents (ASI08 cascading failures)
 * @param scopes         permissions the run must hold to call the tool
 */
public record ToolPolicy(String name, String description, SideEffect sideEffect, JsonNode argsSchema,
                         boolean resultTrusted, boolean requiresApproval, int maxCallsPerRun, Set<String> scopes) {
    public ToolPolicy {
        argsSchema = Json.orNull(argsSchema);
        scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
        if (maxCallsPerRun <= 0) {
            maxCallsPerRun = 20;
        }
    }
}
