package com.lazydevs.agents.api.health;

/**
 * Something this server cannot work without, checked by {@code GET /health}. Every HealthCheck bean is reported under its
 * {@link #name}, and the server is up only when all of them are. Declare a bean to add a check; a bean named
 * {@code databaseHealthCheck} replaces the built-in database check.
 *
 * <p>Contract: {@link #check} runs on its own virtual thread, never twice at the same time, and its outcome is shared by all
 * callers for a short while. It counts as down when it takes longer than the server waits. It is not interrupted then, so
 * it should bound its own waiting: until it returns, it is not started again.
 */
public interface HealthCheck {

    /** Shown to anyone who can reach the server, so a plain word such as "database" and never an address. */
    String name();

    /** Returns when healthy and throws when not. The reason is logged, not sent to the caller. */
    void check() throws Exception;
}
