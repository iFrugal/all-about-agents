package com.lazydevs.agents.runtime.limit;

import java.time.Duration;

import com.lazydevs.agents.runtime.model.ModelException;

/**
 * Limits on LLM calls: requests per minute, tokens per minute and calls in flight, per provider, per model and per
 * tenant. Every model call on the platform (agents, router fallbacks, LLM judges, simulated users) asks for a permit
 * first. The default implementation keeps its counts in memory, so with several servers each one enforces the
 * limits on its own; an implementation backed by a shared store (Redis, the database) can replace it.
 */
public interface LlmRateLimiter {

    /**
     * Waits for room under every limit that applies to {@code modelId} ("provider:model") and {@code tenant}, up to
     * the configured maximum wait. Throws {@link ModelException.Kind#RATE_LIMITED} when there is no room in time,
     * so the router can try the next model or the caller can report "try again later".
     *
     * @param estimatedTokens input plus expected output tokens; corrected with {@link Permit#used(long)}
     */
    Permit acquire(String modelId, String tenant, long estimatedTokens) throws ModelException;

    /**
     * Like {@link #acquire(String, String, long)} with a maximum wait of its own: zero takes a permit only if there is
     * room now. An interrupted thread, or work that was stopped ({@code RateLimitWait}), waits no longer. A limiter that
     * does not override this waits up to its configured maximum.
     */
    default Permit acquire(String modelId, String tenant, long estimatedTokens, Duration maxWait) throws ModelException {
        return acquire(modelId, tenant, estimatedTokens);
    }

    /**
     * The provider answered 429: hold calls to this model until {@code retryAfter} has passed, or for a short while
     * when the provider did not say (null).
     */
    void backoff(String modelId, Duration retryAfter);

    /** A granted call. Close it when the call ends, successful or not. */
    interface Permit extends AutoCloseable {
        /** The tokens the call really used, from the provider's usage report. */
        void used(long tokens);

        @Override
        void close();
    }

    Permit NO_OP = new Permit() {
        @Override public void used(long tokens) {}
        @Override public void close() {}
    };

    LlmRateLimiter NONE = new LlmRateLimiter() {
        @Override public Permit acquire(String modelId, String tenant, long estimatedTokens) { return NO_OP; }
        @Override public void backoff(String modelId, Duration retryAfter) {}
    };

    /** A rough token count for text: about four characters a token. */
    static long estimateTokens(long chars, Integer maxOutputTokens) {
        return Math.max(1, chars / 4) + (maxOutputTokens == null ? 1000 : maxOutputTokens);
    }
}
