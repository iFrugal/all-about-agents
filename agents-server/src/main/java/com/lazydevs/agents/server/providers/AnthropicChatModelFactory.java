package com.lazydevs.agents.server.providers;

import java.util.Set;

import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.stereotype.Component;

/** Anthropic's Messages API. */
@Component
public class AnthropicChatModelFactory implements ChatModelFactory {

    @Override
    public Set<String> types() {
        return Set.of(ProviderConfig.ANTHROPIC);
    }

    @Override
    public ChatModel create(ProviderConfig p, String model, String apiKey) {
        var b = AnthropicChatOptions.builder().model(model).apiKey(apiKey);
        if (p.endpoint() != null) b.baseUrl(p.endpoint());
        return AnthropicChatModel.builder().options(b.build()).build();
    }
}
