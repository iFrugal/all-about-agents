package com.lazydevs.agents.api.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.api.kb.CachingEmbedder;
import com.lazydevs.agents.api.store.EmbeddingCacheStore;
import com.lazydevs.agents.runtime.kb.Embedder;

/** What every {@link EmbeddingCacheStore} must do: give back the exact vector, per embedder, and keep the first one stored. */
public abstract class EmbeddingCacheStoreContract {

    protected abstract EmbeddingCacheStore newStore();

    @Test
    void keepsVectorsPerEmbedder() {
        EmbeddingCacheStore s = newStore();
        float[] v = {0.25f, -1.5f, 3.0e-7f, Float.MIN_VALUE};
        s.put("azure:small", "a".repeat(64), v);
        s.put("azure:small", "a".repeat(64), new float[] {9f});
        assertThat(s.find("azure:small", "a".repeat(64)).orElseThrow()).containsExactly(v);
        assertThat(s.find("openai:large", "a".repeat(64))).isEmpty();
        assertThat(s.find("azure:small", "b".repeat(64))).isEmpty();
    }

    @Test
    void cachingEmbedderCallsTheModelOncePerText() {
        AtomicInteger calls = new AtomicInteger();
        Embedder model = new Embedder() {
            public String id() { return "test:model"; }
            public float[] embed(String text) { calls.incrementAndGet(); return new float[] {text.length(), 1f}; }
        };
        var cached = new CachingEmbedder(model, newStore());
        assertThat(cached.embed("refund policy")).containsExactly(13f, 1f);
        assertThat(cached.embed("refund policy")).containsExactly(13f, 1f);
        cached.embed("shipping");
        assertThat(calls.get()).isEqualTo(2);
        assertThat(cached.id()).isEqualTo("test:model");
    }
}
