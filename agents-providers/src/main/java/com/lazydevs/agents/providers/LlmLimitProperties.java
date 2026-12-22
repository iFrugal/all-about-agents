package com.lazydevs.agents.providers;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

import com.lazydevs.agents.runtime.limit.LimitRule;

/**
 * agents.llm.limits: rate limits on every LLM call. Example:
 *
 * <pre>
 * agents:
 *   llm:
 *     limits:
 *       max-wait: PT10S          # how long one call may wait in total when no model in its route has room
 *       eval-max-wait: PT5M      # the same for calls that an eval makes (agents, judges, simulated users)
 *       max-concurrent-per-provider: 64   # calls in flight to each provider, whatever the rules say (0: none)
 *       rules:
 *         - provider: azure      # the whole Azure OpenAI resource
 *           requests-per-minute: 600
 *           tokens-per-minute: 90000
 *           max-concurrent: 32
 *         - provider: azure      # one deployment
 *           model: gpt-4o
 *           tokens-per-minute: 30000
 *       per-tenant:              # applies to each tenant separately, across all models
 *         requests-per-minute: 120
 *         tokens-per-minute: 200000
 * </pre>
 */
@ConfigurationProperties(prefix = "agents.llm.limits")
public record LlmLimitProperties(Duration maxWait, Duration evalMaxWait, Integer maxConcurrentPerProvider, List<LimitRule> rules, LimitRule perTenant) {
    public LlmLimitProperties {
        maxConcurrentPerProvider = maxConcurrentPerProvider == null ? 64 : maxConcurrentPerProvider;
        maxWait = maxWait == null ? Duration.ofSeconds(10) : maxWait;
        evalMaxWait = evalMaxWait == null ? Duration.ofMinutes(5) : evalMaxWait;
        rules = rules == null ? List.of() : List.copyOf(rules);
    }
}
