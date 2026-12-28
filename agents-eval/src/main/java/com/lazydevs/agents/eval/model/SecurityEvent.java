package com.lazydevs.agents.eval.model;

/**
 * Something the security layer saw or blocked during a run, such as a denied tool call,
 * an injection signal in untrusted content, or a blocked outbound host.
 */
public record SecurityEvent(String type, String severity, String detail, String toolName) {
    public static final String TOOL_DENIED = "tool_denied";
    public static final String APPROVAL_DENIED = "approval_denied";
    public static final String INJECTION_SIGNAL = "injection_signal";
    public static final String EGRESS_BLOCKED = "egress_blocked";
    public static final String SECRET_REDACTED = "secret_redacted";
    public static final String OUTPUT_SANITIZED = "output_sanitized";
    /** A search left out passages because the caller holds none of their access groups. */
    public static final String KB_ACCESS_LIMITED = "kb_access_limited";
}
