package com.lazydevs.agents.runtime.limit;

import java.time.Duration;

import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.runtime.model.DeltaSink;
import com.lazydevs.agents.runtime.model.ModelClient;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ModelRequest;

/**
 * Puts a model behind the rate limiter: each call waits for a permit (as long as {@link RateLimitWait} allows, or else
 * the limiter's own maximum), settles the tokens it really used, and a provider 429 holds further calls to the model
 * for the provider's Retry-After. It does not repeat the call: that is up to the router.
 */
public final class RateLimitedModelClient implements ModelClient {

    private final ModelClient delegate;
    private final LlmRateLimiter limiter;

    public RateLimitedModelClient(ModelClient delegate, LlmRateLimiter limiter) {
        this.delegate = delegate;
        this.limiter = limiter;
    }

    public static ModelClient wrap(ModelClient client, LlmRateLimiter limiter) {
        return client == null || limiter == null || limiter == LlmRateLimiter.NONE || client instanceof RateLimitedModelClient
                ? client : new RateLimitedModelClient(client, limiter);
    }

    @Override
    public String id() {
        return delegate.id();
    }

    @Override
    public ModelReply complete(ModelRequest request) throws ModelException {
        return call(request, null);
    }

    @Override
    public ModelReply stream(ModelRequest request, DeltaSink sink) throws ModelException {
        return call(request, sink);
    }

    private ModelReply call(ModelRequest request, DeltaSink sink) throws ModelException {
        long estimate = LlmRateLimiter.estimateTokens(request.inputChars(), request.maxTokens());
        try (var permit = acquire(estimate)) {
            try {
                ModelReply reply = sink == null ? delegate.complete(request) : delegate.stream(request, sink);
                permit.used(reply.usage().inputTokens() + reply.usage().outputTokens());
                return reply;
            } catch (ModelException e) {
                if (e.kind() == ModelException.Kind.RATE_LIMITED && !e.getMessage().startsWith(InMemoryLlmRateLimiter.REFUSED)) {
                    permit.used(0); // Refused calls cost no tokens.
                    limiter.backoff(delegate.id(), e.retryAfter());
                }
                throw e;
            }
        }
    }

    private LlmRateLimiter.Permit acquire(long estimate) throws ModelException {
        RateLimitWait wait = RateLimitWait.current();
        Duration max = wait.max(null);
        wait.started();
        try {
            return max == null ? limiter.acquire(delegate.id(), LlmCallContext.tenant(), estimate)
                    : limiter.acquire(delegate.id(), LlmCallContext.tenant(), estimate, max);
        } finally {
            wait.ended();
        }
    }
}
