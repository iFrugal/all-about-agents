package com.lazydevs.agents.api.kb;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

import com.lazydevs.agents.api.store.EmbeddingCacheStore;
import com.lazydevs.agents.runtime.kb.Embedder;

/** An embedder that remembers its vectors in an {@link EmbeddingCacheStore}, so the same text is embedded once. */
public final class CachingEmbedder implements Embedder {

    private final Embedder inner;
    private final EmbeddingCacheStore cache;

    public CachingEmbedder(Embedder inner, EmbeddingCacheStore cache) {
        this.inner = inner;
        this.cache = cache;
    }

    @Override
    public String id() {
        return inner.id();
    }

    @Override
    public float[] embed(String text) {
        String key = hash(text == null ? "" : text);
        var hit = cache.find(inner.id(), key);
        if (hit.isPresent()) return hit.get();
        float[] v = inner.embed(text);
        cache.put(inner.id(), key, v);
        return v;
    }

    static String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
