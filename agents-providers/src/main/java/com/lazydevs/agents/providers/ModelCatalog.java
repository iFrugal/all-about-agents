package com.lazydevs.agents.providers;

import com.lazydevs.agents.runtime.limit.LlmRateLimiter;
import com.lazydevs.agents.runtime.limit.RateLimitedModelClient;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;


import com.lazydevs.agents.runtime.model.ModelClient;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ModelRequest;

/**
 * Resolves model ids ("{provider}:{model}") to harness clients through the provider registry. Clients can also
 * be registered directly (scripted models in tests, a custom in-house client).
 */
public class ModelCatalog {

    private final ProviderRegistry providers;
    private final Map<String, ModelClient> registered = new ConcurrentHashMap<>();
    private final Map<String, ModelClient> cache = new ConcurrentHashMap<>();

    private final LlmRateLimiter limiter;

    public ModelCatalog(ProviderRegistry providers) {
        this(providers, LlmRateLimiter.NONE);
    }

    public ModelCatalog(ProviderRegistry providers, LlmRateLimiter limiter) {
        this.providers = providers;
        this.limiter = limiter;
    }

    public void register(ModelClient client) {
        registered.put(client.id(), client);
    }

    /**
     * The client for an id. An unknown provider gives null; a known provider that cannot serve (no key, model
     * not allowed) gives a client that fails with the reason, so the router records it and moves on.
     */
    public ModelClient get(String id) {
        ModelClient r = registered.get(id);
        if (r != null) {
            return RateLimitedModelClient.wrap(r, limiter);
        }
        int i = id == null ? -1 : id.indexOf(':');
        if (i <= 0 || !providers.has(id.substring(0, i))) {
            return null;
        }
        ModelClient cached = cache.get(id);
        if (cached != null) {
            return cached;
        }
        try {
            ModelClient c = RateLimitedModelClient.wrap(new SpringAiModelClient(id, id.substring(i + 1), providers.chatModel(id), providers.price(id)), limiter);
            cache.put(id, c);
            return c;
        } catch (RuntimeException e) {
            String reason = e.getMessage();
            return new ModelClient() {
                public String id() { return id; }
                public ModelReply complete(ModelRequest request) throws ModelException {
                    throw new ModelException(ModelException.Kind.UNAVAILABLE, "not configured: " + reason);
                }
            };
        }
    }
}
