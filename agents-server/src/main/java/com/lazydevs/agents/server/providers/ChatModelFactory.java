package com.lazydevs.agents.server.providers;

import java.util.List;
import java.util.Set;

import org.springframework.ai.chat.model.ChatModel;

/**
 * Creates chat models for one or more provider types (the {@code type} of a provider entry). Register a bean to
 * support a new kind of provider; {@link ProviderRegistry} looks factories up by type and never names a vendor.
 */
public interface ChatModelFactory {

    /** Provider types this factory serves, for example "openai" and "openai-compatible". */
    Set<String> types();

    /**
     * @param apiKey the key read from the provider's environment variable, or null when the provider uses keyless
     *               (Entra) sign-in. Never log it.
     */
    ChatModel create(ProviderConfig provider, String model, String apiKey);

    static List<ChatModelFactory> builtins() {
        return List.of(new OpenAiChatModelFactory(), new AzureOpenAiChatModelFactory(), new AnthropicChatModelFactory());
    }
}
