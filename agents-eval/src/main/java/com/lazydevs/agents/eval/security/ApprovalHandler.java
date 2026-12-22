package com.lazydevs.agents.eval.security;

import tools.jackson.databind.JsonNode;

/** Human-in-the-loop decision for a risky tool call (OWASP ASI09 human-agent trust). */
@FunctionalInterface
public interface ApprovalHandler {

    record Request(String tool, JsonNode arguments, SideEffect sideEffect, String reason) {}

    boolean approve(Request request);

    /** Default for unattended runs and evals: nothing risky happens without a person. */
    ApprovalHandler DENY_ALL = r -> false;
    ApprovalHandler APPROVE_ALL = r -> true;
}
