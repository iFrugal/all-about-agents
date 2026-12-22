package com.lazydevs.agents.eval.config;

/** Default judge model for LLM-judge scorers. Provider is "offline" or any configured provider (anthropic, openai, azure, ...). */
public record JudgeSpec(String provider, String model, Double temperature, Integer maxTokens) {
    public static final JudgeSpec OFFLINE = new JudgeSpec("offline", "offline-heuristic", 0.0, 512);

    public String id() {
        return provider + ":" + model;
    }

    public double temperatureOrDefault() {
        return temperature == null ? 0.0 : temperature;
    }

    public int maxTokensOrDefault() {
        return maxTokens == null ? 1024 : maxTokens;
    }
}
