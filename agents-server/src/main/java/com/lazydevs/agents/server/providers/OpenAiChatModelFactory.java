package com.lazydevs.agents.server.providers;

import java.util.Set;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;

/** OpenAI, and anything that speaks the OpenAI chat completions API (vLLM, Ollama, LiteLLM, gateways). */
@Component
public class OpenAiChatModelFactory implements ChatModelFactory {

    @Override
    public Set<String> types() {
        return Set.of(ProviderConfig.OPENAI, ProviderConfig.COMPATIBLE);
    }

    @Override
    public ChatModel create(ProviderConfig p, String model, String apiKey) {
        var b = OpenAiChatOptions.builder().model(model).timeout(p.timeout()).maxRetries(p.retries()).apiKey(apiKey);
        if (p.endpoint() != null) b.baseUrl(p.endpoint());
        return OpenAiChatModel.builder().options(b.build()).build();
    }
}
