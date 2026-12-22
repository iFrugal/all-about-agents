package com.lazydevs.agents.eval.judge;

import java.util.concurrent.atomic.AtomicInteger;

/** Wraps a gateway with the judge cache. Counts calls so reports can show judge spend. */
public final class CachingJudgeGateway implements JudgeGateway {

    private final JudgeGateway delegate;
    private final JudgeCache cache;
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger hits = new AtomicInteger();

    public CachingJudgeGateway(JudgeGateway delegate, JudgeCache cache) {
        this.delegate = delegate;
        this.cache = cache;
    }

    @Override
    public JudgeResponse complete(JudgeRequest request) {
        String key = request.cacheKey();
        var hit = cache.get(key);
        if (hit.isPresent()) {
            hits.incrementAndGet();
            return hit.get().asCached();
        }
        calls.incrementAndGet();
        JudgeResponse r = delegate.complete(request);
        cache.put(key, r);
        return r;
    }

    public int providerCalls() {
        return calls.get();
    }

    public int cacheHits() {
        return hits.get();
    }
}
