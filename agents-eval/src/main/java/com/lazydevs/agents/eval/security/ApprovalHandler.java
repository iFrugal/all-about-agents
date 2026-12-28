package com.lazydevs.agents.eval.security;

import tools.jackson.databind.JsonNode;

/** Human-in-the-loop decision for a risky tool call (OWASP ASI09 human-agent trust). */
@FunctionalInterface
public interface ApprovalHandler {

    record Request(String tool, JsonNode arguments, SideEffect sideEffect, String reason) {}

    /** What came of a request. Everything but {@code APPROVED} is a denial; they differ in what the model is told. */
    enum Answer {
        APPROVED,
        /** A person looked at the call and said no. */
        REFUSED,
        /** Nobody decided before the request ran out. */
        EXPIRED,
        /** The run was stopped while the request waited. */
        CANCELLED,
        /** There is nobody to ask, as in evals and unattended runs. */
        UNATTENDED
    }

    boolean approve(Request request);

    /** Override this to say why a call was denied; a handler that only answers yes or no counts as unattended. */
    default Answer answer(Request request) {
        return approve(request) ? Answer.APPROVED : Answer.UNATTENDED;
    }

    /** Default for unattended runs and evals: nothing risky happens without a person. */
    ApprovalHandler DENY_ALL = r -> false;
    ApprovalHandler APPROVE_ALL = r -> true;
}
