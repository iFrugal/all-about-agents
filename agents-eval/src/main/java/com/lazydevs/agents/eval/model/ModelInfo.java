package com.lazydevs.agents.eval.model;

/**
 * What the agent says it called. {@code requested} is the name in the agent's config (often an alias or
 * deployment name), {@code reported} is the model id the provider returned, {@code fingerprint} is any
 * build or system fingerprint the provider exposes. Drift attribution compares these across runs.
 */
public record ModelInfo(String requested, String reported, String fingerprint) {
    public static final ModelInfo UNKNOWN = new ModelInfo(null, null, null);

    public String identity() {
        return (reported == null ? String.valueOf(requested) : reported)
                + (fingerprint == null ? "" : "#" + fingerprint);
    }
}
