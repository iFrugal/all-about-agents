package com.lazydevs.agents.runtime.kb;

/** Turns text into a vector. Real deployments use a provider embedding model behind this interface. */
public interface Embedder {
    String id();

    float[] embed(String text);
}
