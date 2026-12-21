package dev.agentrel.app.harness;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import dev.agentrel.harness.model.ModelClient;

/**
 * Resolves model ids such as "anthropic:claude-sonnet-5-6" or "openai:gpt-5.2" to clients. Keys come from the
 * environment only. Extra clients (a self-hosted model, or scripted models in tests) can be registered.
 */
@Component
public class ModelCatalog {

    private final ObjectProvider<AnthropicChatModel> anthropic;
    private final ObjectProvider<OpenAiChatModel> openai;
    private final Map<String, ModelClient> registered = new ConcurrentHashMap<>();
    private final Map<String, ModelClient> cache = new ConcurrentHashMap<>();

    public ModelCatalog(ObjectProvider<AnthropicChatModel> anthropic, ObjectProvider<OpenAiChatModel> openai) {
        this.anthropic = anthropic;
        this.openai = openai;
    }

    public void register(ModelClient client) {
        registered.put(client.id(), client);
    }

    /** The client for an id, or null if the provider is unknown or has no key configured. */
    public ModelClient get(String id) {
        ModelClient r = registered.get(id);
        if (r != null) {
            return r;
        }
        int i = id.indexOf(':');
        if (i <= 0) {
            return null;
        }
        String provider = id.substring(0, i), model = id.substring(i + 1);
        return cache.computeIfAbsent(id, x -> switch (provider) {
            case "anthropic" -> keyed("ANTHROPIC_API_KEY") ? new SpringAiModelClient(id, model, anthropic.getIfAvailable()) : null;
            case "openai" -> keyed("OPENAI_API_KEY") ? new SpringAiModelClient(id, model, openai.getIfAvailable()) : null;
            default -> null;
        });
    }

    private static boolean keyed(String env) {
        return !"not-set".equals(System.getenv().getOrDefault(env, "not-set"));
    }
}
