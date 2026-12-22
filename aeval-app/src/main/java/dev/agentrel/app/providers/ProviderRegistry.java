package dev.agentrel.app.providers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.setup.AzureOpenAiCredentials;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;

import com.azure.identity.DefaultAzureCredentialBuilder;
import com.openai.azure.AzureOpenAIServiceVersion;

/**
 * The one place that knows about LLM providers. Agents, the LLM judge, the user simulator and the router all
 * resolve "{provider}:{model}" here, so adding a provider is configuration, not code.
 *
 * <p>Built in, needing only their key in the environment: "anthropic" (ANTHROPIC_API_KEY) and "openai"
 * (OPENAI_API_KEY). "azure" is added automatically when AZURE_OPENAI_ENDPOINT is set (key from
 * AZURE_OPENAI_API_KEY, or keyless with AZURE_OPENAI_AUTH=entra). Any number of others come from aeval.providers.
 */
@Component
@EnableConfigurationProperties(ProviderProperties.class)
public class ProviderRegistry {

    private static final Logger log = LoggerFactory.getLogger(ProviderRegistry.class);

    public record Status(String name, String type, String endpoint, String auth, boolean ready, String problem, List<String> models) {}

    private final Map<String, ProviderConfig> providers = new LinkedHashMap<>();
    private final Map<String, ChatModel> models = new ConcurrentHashMap<>();
    private final Function<String, String> env;

    @Autowired
    public ProviderRegistry(ProviderProperties props) {
        this(props, System::getenv);
    }

    public ProviderRegistry(ProviderProperties props, Function<String, String> env) {
        this.env = env;
        add(new ProviderConfig("anthropic", ProviderConfig.ANTHROPIC, null, "ANTHROPIC_API_KEY", "key", null, null, null, null));
        add(new ProviderConfig("openai", ProviderConfig.OPENAI, null, "OPENAI_API_KEY", "key", null, null, null, null));
        String azure = env.apply("AZURE_OPENAI_ENDPOINT");
        if (azure != null && !azure.isBlank()) {
            String deployments = env.apply("AZURE_OPENAI_DEPLOYMENTS");
            add(new ProviderConfig("azure", ProviderConfig.AZURE, azure.strip(), "AZURE_OPENAI_API_KEY",
                    blankToNull(env.apply("AZURE_OPENAI_AUTH")), blankToNull(env.apply("AZURE_OPENAI_API_VERSION")),
                    deployments == null || deployments.isBlank() ? List.of() : List.of(deployments.split("\\s*,\\s*")), null, null));
        }
        for (ProviderConfig p : props.providers()) {
            add(p);
        }
    }

    private void add(ProviderConfig p) {
        p.validate();
        providers.put(p.name(), p);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    public List<Status> status() {
        List<Status> out = new ArrayList<>();
        for (ProviderConfig p : providers.values()) {
            String problem = problem(p);
            out.add(new Status(p.name(), p.type(), p.endpoint(), p.entra() ? "entra" : "key from $" + p.apiKeyEnv(), problem == null, problem, p.models()));
        }
        return out;
    }

    String problem(ProviderConfig p) {
        if (p.entra()) return null;
        String k = env.apply(p.apiKeyEnv());
        return k == null || k.isBlank() || "not-set".equals(k) ? "environment variable " + p.apiKeyEnv() + " is not set" : null;
    }

    /** "{provider}:{model}" to a chat model. Throws with a clear reason when it cannot be served. */
    public ChatModel chatModel(String modelId) {
        int i = modelId == null ? -1 : modelId.indexOf(':');
        if (i <= 0 || i == modelId.length() - 1) throw new IllegalArgumentException("model ids look like provider:model, got '" + modelId + "'");
        String name = modelId.substring(0, i), model = modelId.substring(i + 1);
        ProviderConfig p = providers.get(name);
        if (p == null) throw new IllegalArgumentException("unknown provider '" + name + "'. Configured: " + providers.keySet());
        if (!p.models().isEmpty() && !p.models().contains(model)) {
            throw new IllegalArgumentException("model '" + model + "' is not in the allowed list of provider " + name);
        }
        String problem = problem(p);
        if (problem != null) throw new IllegalStateException("provider " + name + ": " + problem);
        return models.computeIfAbsent(modelId, x -> build(p, model));
    }

    /**
     * Per-call options in the model's own options type (each provider requires its own), starting from the
     * model's defaults so the endpoint, deployment and credentials it was built with are kept.
     */
    public static org.springframework.ai.chat.prompt.ChatOptions options(ChatModel model, Double temperature, Integer maxTokens,
                                                                         List<org.springframework.ai.tool.ToolCallback> tools) {
        if (model.getDefaultOptions() instanceof org.springframework.ai.model.tool.ToolCallingChatOptions defaults) {
            var b = defaults.mutate();
            if (temperature != null) b.temperature(temperature);
            if (maxTokens != null) b.maxTokens(maxTokens);
            if (tools != null && !tools.isEmpty()) b.toolCallbacks(tools);
            return b.build();
        }
        var b = org.springframework.ai.model.tool.ToolCallingChatOptions.builder();
        if (temperature != null) b.temperature(temperature);
        if (maxTokens != null) b.maxTokens(maxTokens);
        if (tools != null && !tools.isEmpty()) b.toolCallbacks(tools);
        return b.build();
    }

    public boolean has(String providerName) {
        return providers.containsKey(providerName);
    }

    ChatModel build(ProviderConfig p, String model) {
        log.info("Creating chat model {}:{} ({})", p.name(), model, p.type());
        if (ProviderConfig.ANTHROPIC.equals(p.type())) {
            var b = AnthropicChatOptions.builder().model(model).apiKey(env.apply(p.apiKeyEnv()));
            if (p.endpoint() != null) b.baseUrl(p.endpoint());
            return AnthropicChatModel.builder().options(b.build()).build();
        }
        var b = OpenAiChatOptions.builder().model(model).timeout(p.timeout()).maxRetries(p.retries());
        if (p.endpoint() != null) b.baseUrl(p.endpoint());
        if (ProviderConfig.AZURE.equals(p.type())) {
            b.microsoftFoundry(true).deploymentName(model);
            if (p.apiVersion() != null) b.microsoftFoundryServiceVersion(AzureOpenAIServiceVersion.fromString(p.apiVersion()));
        }
        if (p.entra()) {
            b.credential(AzureOpenAiCredentials.from(new DefaultAzureCredentialBuilder().build()));
        } else {
            b.apiKey(env.apply(p.apiKeyEnv()));
        }
        return OpenAiChatModel.builder().options(b.build()).build();
    }
}
