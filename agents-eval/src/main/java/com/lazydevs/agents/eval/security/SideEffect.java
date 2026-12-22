package com.lazydevs.agents.eval.security;

/** What a tool can do to the world, from harmless to irreversible. Higher levels get stricter checks. */
public enum SideEffect {
    /** Pure computation. */
    NONE,
    /** Reads data the run is allowed to see. */
    READ,
    /** Changes state inside the system of record and can be undone. */
    WRITE,
    /** Sends data outside the trust boundary (email, webhook, HTTP POST). Exfiltration risk. */
    EXTERNAL,
    /** Cannot be undone (payment, deletion). */
    IRREVERSIBLE;

    public boolean atLeast(SideEffect other) {
        return compareTo(other) >= 0;
    }
}
