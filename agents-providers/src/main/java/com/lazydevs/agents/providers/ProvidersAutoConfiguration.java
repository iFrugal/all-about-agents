package com.lazydevs.agents.providers;

import com.lazydevs.agents.runtime.limit.InMemoryLlmRateLimiter;
import com.lazydevs.agents.runtime.limit.LlmRateLimiter;

import java.util.List;

import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;

import com.lazydevs.agents.eval.judge.JudgeGateway;

/**
 * LLM providers. The three built-in ChatModelFactory beans can each be replaced by name; any other ChatModelFactory
 * bean adds a provider type. The registry, judge gateway and model catalog back off for an application's own bean.
 */
@AutoConfiguration
@EnableConfigurationProperties({ProviderProperties.class, LlmLimitProperties.class})
public class ProvidersAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "openAiChatModelFactory")
    ChatModelFactory openAiChatModelFactory() {
        return new OpenAiChatModelFactory();
    }

    @Bean
    @ConditionalOnMissingBean(name = "azureOpenAiChatModelFactory")
    ChatModelFactory azureOpenAiChatModelFactory() {
        return new AzureOpenAiChatModelFactory();
    }

    @Bean
    @ConditionalOnMissingBean(name = "anthropicChatModelFactory")
    ChatModelFactory anthropicChatModelFactory() {
        return new AnthropicChatModelFactory();
    }

    @Bean
    @ConditionalOnMissingBean
    ProviderRegistry providerRegistry(ProviderProperties props, List<ChatModelFactory> factories) {
        return new ProviderRegistry(props, factories);
    }

    @Bean
    @ConditionalOnMissingBean
    JudgeGateway judgeGateway(ProviderRegistry providers, LlmRateLimiter limiter, LlmLimitProperties limits) {
        return new SpringAiJudgeGateway(providers, limiter, limits.maxWait());
    }

    /** Rate limits on every model call, from agents.llm.limits. Replace the bean to keep counts in a shared store. */
    @Bean
    @ConditionalOnMissingBean
    LlmRateLimiter llmRateLimiter(LlmLimitProperties limits) {
        return new InMemoryLlmRateLimiter(limits.rules(), limits.perTenant(), limits.maxWait(), limits.maxConcurrentPerProvider());
    }

    @Bean
    @ConditionalOnMissingBean
    ModelCatalog modelCatalog(ProviderRegistry providers, LlmRateLimiter limiter) {
        return new ModelCatalog(providers, limiter);
    }
}
