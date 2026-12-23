package com.lazydevs.agents.api.store;

import java.util.Optional;

/**
 * Vectors already computed by an embedding model, keyed by the embedder's id and a hash of the text. The text itself
 * is never stored. Lets a knowledge base be rebuilt after a restart without paying the provider again.
 */
public interface EmbeddingCacheStore {

    Optional<float[]> find(String embedder, String textHash);

    /** Stores the vector; a vector already stored for the same key is kept. */
    void put(String embedder, String textHash, float[] vector);
}
