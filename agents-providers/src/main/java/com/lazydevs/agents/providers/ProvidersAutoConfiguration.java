package com.lazydevs.agents.providers;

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
@EnableConfigurationProperties(ProviderProperties.class)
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
    JudgeGateway judgeGateway(ProviderRegistry providers) {
        return new SpringAiJudgeGateway(providers);
    }

    @Bean
    @ConditionalOnMissingBean
    ModelCatalog modelCatalog(ProviderRegistry providers) {
        return new ModelCatalog(providers);
    }
}
