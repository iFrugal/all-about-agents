package com.lazydevs.agents.runtime.kb;

/**
 * Offline stand-in for an embedding model: hashed unigrams and character trigrams, L2-normalised. It captures
 * spelling-level similarity only, not meaning, and exists so retrieval runs in tests and offline demos.
 */
public final class HashingEmbedder implements Embedder {

    private final int dims;

    public HashingEmbedder(int dims) {
        this.dims = dims;
    }

    @Override
    public String id() {
        return "hashing-" + dims;
    }

    @Override
    public float[] embed(String text) {
        float[] v = new float[dims];
        for (String t : Tokens.of(text)) {
            v[Math.floorMod(t.hashCode(), dims)] += 1f;
            String padded = "#" + t + "#";
            for (int i = 0; i + 3 <= padded.length(); i++) {
                v[Math.floorMod(padded.substring(i, i + 3).hashCode() * 31, dims)] += 0.5f;
            }
        }
        double norm = 0;
        for (float x : v) norm += x * x;
        if (norm > 0) {
            float inv = (float) (1 / Math.sqrt(norm));
            for (int i = 0; i < dims; i++) v[i] *= inv;
        }
        return v;
    }
}
