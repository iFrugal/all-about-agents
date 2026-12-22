package com.lazydevs.agents.runtime.limit;

/**
 * One limit. {@code provider} alone limits all of a provider's models together (an Azure OpenAI resource's quota);
 * with {@code model} it limits one model or deployment. 0 or null means no limit of that kind.
 */
public record LimitRule(String provider, String model, Integer requestsPerMinute, Long tokensPerMinute, Integer maxConcurrent) {

    public int rpm() {
        return requestsPerMinute == null ? 0 : Math.max(0, requestsPerMinute);
    }

    public long tpm() {
        return tokensPerMinute == null ? 0 : Math.max(0, tokensPerMinute);
    }

    public int concurrent() {
        return maxConcurrent == null ? 0 : Math.max(0, maxConcurrent);
    }

    boolean isEmpty() {
        return rpm() == 0 && tpm() == 0 && concurrent() == 0;
    }
}
