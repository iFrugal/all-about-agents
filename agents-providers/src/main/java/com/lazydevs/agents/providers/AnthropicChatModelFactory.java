package com.lazydevs.agents.providers;

import java.util.Set;

import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.model.ChatModel;

/** Anthropic's Messages API. */
public class AnthropicChatModelFactory implements ChatModelFactory {

    @Override
    public Set<String> types() {
        return Set.of(ProviderConfig.ANTHROPIC);
    }

    @Override
    public ChatModel create(ProviderConfig p, String model, String apiKey) {
        var b = AnthropicChatOptions.builder().model(model).maxRetries(0).apiKey(apiKey);
        b.timeout(p.timeout());
        if (p.endpoint() != null) b.baseUrl(p.endpoint());
        return new RetryingChatModel(AnthropicChatModel.builder().options(b.build()).build(), p.retries());
    }
}
