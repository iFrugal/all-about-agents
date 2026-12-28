package com.lazydevs.agents.store.jdbc;

import java.nio.ByteBuffer;
import java.util.Base64;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;

import com.lazydevs.agents.api.store.EmbeddingCacheStore;

/** Vectors as base64 of little-endian floats, so the same column works on every database. */
public class JdbcEmbeddingCacheStore implements EmbeddingCacheStore {

    private final JdbcClient jdbc;

    public JdbcEmbeddingCacheStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<float[]> find(String embedder, String textHash) {
        return jdbc.sql("select dims, vector from kb_embeddings where embedder = ? and text_hash = ?").params(embedder, textHash)
                .query((rs, i) -> decode(rs.getString("vector"), rs.getInt("dims"))).optional();
    }

    @Override
    public void put(String embedder, String textHash, float[] vector) {
        try {
            jdbc.sql("insert into kb_embeddings (embedder, text_hash, dims, vector) values (?, ?, ?, ?)")
                    .params(embedder, textHash, vector.length, encode(vector)).update();
        } catch (DuplicateKeyException e) {
            // Another node stored it first; vectors for the same text and model are the same.
        }
    }

    static String encode(float[] v) {
        ByteBuffer b = ByteBuffer.allocate(v.length * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (float f : v) b.putFloat(f);
        return Base64.getEncoder().encodeToString(b.array());
    }

    static float[] decode(String s, int dims) {
        ByteBuffer b = ByteBuffer.wrap(Base64.getDecoder().decode(s)).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        float[] v = new float[dims];
        for (int i = 0; i < dims; i++) v[i] = b.getFloat();
        return v;
    }
}
