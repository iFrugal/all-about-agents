package com.lazydevs.agents.providers;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.beans.factory.annotation.Autowired;


/**
 * The one place that knows about LLM providers. Agents, the LLM judge, the user simulator and the router all
 * resolve "{provider}:{model}" here, so adding a provider is configuration, not code. A new kind of provider
 * (a new wire protocol) is a {@link ChatModelFactory} bean; no edit here.
 *
 * <p>Built in, needing only their key in the environment: "anthropic" (ANTHROPIC_API_KEY) and "openai"
 * (OPENAI_API_KEY). "azure" is added automatically when AZURE_OPENAI_ENDPOINT is set (key from
 * AZURE_OPENAI_API_KEY, or keyless with AZURE_OPENAI_AUTH=entra). Any number of others come from agents.providers.
 */
public class ProviderRegistry {

    private static final Logger log = LoggerFactory.getLogger(ProviderRegistry.class);

    public record Status(String name, String type, String endpoint, String auth, boolean ready, String problem, List<String> models,
                         List<String> pricedModels) {}

    private final Map<String, ProviderConfig> providers = new LinkedHashMap<>();
    private final Map<String, ChatModel> models = new ConcurrentHashMap<>();
    private final Function<String, String> env;
    private final Map<String, ChatModelFactory> factories = new LinkedHashMap<>();

    @Autowired
    public ProviderRegistry(ProviderProperties props, List<ChatModelFactory> factories) {
        this(props, System::getenv, factories);
    }

    /** With the built-in factories, for tests and tools outside Spring. */
    public ProviderRegistry(ProviderProperties props, Function<String, String> env) {
        this(props, env, ChatModelFactory.builtins());
    }

    public ProviderRegistry(ProviderProperties props, Function<String, String> env, List<ChatModelFactory> factories) {
        this.env = env;
        for (ChatModelFactory f : factories) {
            f.types().forEach(t -> this.factories.put(t, f));
        }
        add(new ProviderConfig("anthropic", ProviderConfig.ANTHROPIC, null, "ANTHROPIC_API_KEY", "key", null, null, null, null, null));
        add(new ProviderConfig("openai", ProviderConfig.OPENAI, null, "OPENAI_API_KEY", "key", null, null, null, null, null));
        String azure = env.apply("AZURE_OPENAI_ENDPOINT");
        if (azure != null && !azure.isBlank()) {
            String deployments = env.apply("AZURE_OPENAI_DEPLOYMENTS");
            add(new ProviderConfig("azure", ProviderConfig.AZURE, azure.strip(), "AZURE_OPENAI_API_KEY",
                    blankToNull(env.apply("AZURE_OPENAI_AUTH")), blankToNull(env.apply("AZURE_OPENAI_API_VERSION")),
                    deployments == null || deployments.isBlank() ? List.of() : List.of(deployments.split("\\s*,\\s*")), null, null, null));
        }
        for (ProviderConfig p : props.providers()) {
            ProviderConfig known = providers.get(p.name());
            add(p.pricesOnly() && known != null ? known.withPrices(p.prices()) : p);
        }
    }

    private void add(ProviderConfig p) {
        p.validate();
        if (!factories.containsKey(p.type())) {
            throw new IllegalArgumentException("provider " + p.name() + ": unknown type " + p.type() + ". Known: " + factories.keySet());
        }
        providers.put(p.name(), p);
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    public List<Status> status() {
        List<Status> out = new ArrayList<>();
        for (ProviderConfig p : providers.values()) {
            String problem = problem(p);
            out.add(new Status(p.name(), p.type(), p.endpoint(), p.entra() ? "entra" : "key from $" + p.apiKeyEnv(), problem == null, problem, p.models(),
                    p.prices().stream().map(ProviderConfig.Price::model).toList()));
        }
        return out;
    }

    String problem(ProviderConfig p) {
        if (p.entra()) return null;
        String k = env.apply(p.apiKeyEnv());
        return k == null || k.isBlank() || "not-set".equals(k) ? "environment variable " + p.apiKeyEnv() + " is not set" : null;
    }

    /** The provider for "{provider}:{model}", after the same checks as a chat model: known, allowed model, credentials set. */
    public ProviderConfig servable(String modelId) {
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
        return p;
    }

    /** The API key of a provider that uses one (read from its environment variable, never stored). */
    String apiKey(ProviderConfig p) {
        return env.apply(p.apiKeyEnv());
    }

    /** "{provider}:{model}" to a chat model. Throws with a clear reason when it cannot be served. */
    public ChatModel chatModel(String modelId) {
        ProviderConfig p = servable(modelId);
        String model = modelId.substring(modelId.indexOf(':') + 1);
        return models.computeIfAbsent(modelId, x -> build(p, model));
    }

    /**
     * Per-call options in the model's own options type (each provider requires its own), starting from the
     * model's defaults so the endpoint, deployment and credentials it was built with are kept.
     */
    public static org.springframework.ai.chat.prompt.ChatOptions options(ChatModel model, Double temperature, Integer maxTokens,
                                                                         List<org.springframework.ai.tool.ToolCallback> tools) {
        return options(model, temperature, maxTokens, tools, null, null, false);
    }

    /**
     * Options for one call. {@code outputSchema} asks for the provider's native structured output: on OpenAI and
     * Azure a JSON schema response format, strict when the schema meets strict mode's rules (every object closed and
     * every property required), else best effort; on Anthropic its output format. {@code reasoningEffort} goes to
     * OpenAI as reasoning_effort and to Anthropic as the output effort ("none" and "minimal" become low there).
     */
    public static org.springframework.ai.chat.prompt.ChatOptions options(ChatModel model, Double temperature, Integer maxTokens,
                                                                         List<org.springframework.ai.tool.ToolCallback> tools,
                                                                         tools.jackson.databind.JsonNode outputSchema, String reasoningEffort) {
        return options(model, temperature, maxTokens, tools, outputSchema, reasoningEffort, false);
    }

    /** As above; {@code jsonMode} without a schema asks OpenAI-compatible models for any valid JSON (json_object). */
    public static org.springframework.ai.chat.prompt.ChatOptions options(ChatModel model, Double temperature, Integer maxTokens,
                                                                         List<org.springframework.ai.tool.ToolCallback> tools,
                                                                         tools.jackson.databind.JsonNode outputSchema, String reasoningEffort,
                                                                         boolean jsonMode) {
        org.springframework.ai.model.tool.ToolCallingChatOptions.Builder<?> b =
                model.getDefaultOptions() instanceof org.springframework.ai.model.tool.ToolCallingChatOptions defaults
                        ? defaults.mutate() : org.springframework.ai.model.tool.ToolCallingChatOptions.builder();
        if (temperature != null) b.temperature(temperature);
        if (maxTokens != null) b.maxTokens(maxTokens);
        if (tools != null && !tools.isEmpty()) b.toolCallbacks(tools);
        if (b instanceof org.springframework.ai.openai.OpenAiChatOptions.Builder openAi) {
            if (outputSchema != null) {
                openAi.responseFormat(org.springframework.ai.openai.OpenAiChatModel.ResponseFormat.builder()
                        .type(org.springframework.ai.openai.OpenAiChatModel.ResponseFormat.Type.JSON_SCHEMA)
                        .jsonSchema(com.lazydevs.agents.eval.json.Json.write(outputSchema))
                        .strict(strictCompatible(outputSchema)).build());
            } else if (jsonMode) {
                openAi.responseFormat(org.springframework.ai.openai.OpenAiChatModel.ResponseFormat.builder()
                        .type(org.springframework.ai.openai.OpenAiChatModel.ResponseFormat.Type.JSON_OBJECT).build());
            }
            if (reasoningEffort != null) openAi.reasoningEffort(reasoningEffort);
        } else if (b instanceof org.springframework.ai.anthropic.AnthropicChatOptions.Builder anthropic) {
            if (outputSchema != null) anthropic.outputSchema(com.lazydevs.agents.eval.json.Json.write(outputSchema));
            if (reasoningEffort != null) {
                anthropic.effort(com.anthropic.models.messages.OutputConfig.Effort.of(
                        "none".equals(reasoningEffort) || "minimal".equals(reasoningEffort) ? "low" : reasoningEffort));
            }
        } else if (outputSchema != null && b instanceof org.springframework.ai.model.tool.StructuredOutputChatOptions.Builder<?> structured) {
            structured.outputSchema(com.lazydevs.agents.eval.json.Json.write(outputSchema));
        }
        return b.build();
    }

    /** The configured price of "{provider}:{model}", or null. */
    ProviderConfig.Price price(String modelId) {
        int i = modelId.indexOf(':');
        ProviderConfig p = providers.get(modelId.substring(0, i));
        return p == null ? null : p.price(modelId.substring(i + 1));
    }

    /** Whether OpenAI's strict mode accepts the schema: every object lists all its properties as required and allows no others. */
    static boolean strictCompatible(tools.jackson.databind.JsonNode s) {
        if (s == null || !s.isObject()) return true;
        if (s.has("properties")) {
            if (!s.path("additionalProperties").isBoolean() || s.path("additionalProperties").asBoolean()) return false;
            java.util.Set<String> required = new java.util.HashSet<>();
            s.path("required").forEach(r -> required.add(r.asString()));
            for (String p : s.path("properties").propertyNames()) {
                if (!required.contains(p) || !strictCompatible(s.path("properties").path(p))) return false;
            }
        }
        if (s.has("items") && !strictCompatible(s.get("items"))) return false;
        for (String k : List.of("anyOf", "allOf", "oneOf")) {
            for (var sub : s.path(k)) {
                if (!strictCompatible(sub)) return false;
            }
        }
        for (String k : List.of("$defs", "definitions")) {
            for (var sub : s.path(k)) {
                if (!strictCompatible(sub)) return false;
            }
        }
        return true;
    }

    public boolean has(String providerName) {
        return providers.containsKey(providerName);
    }

    ChatModel build(ProviderConfig p, String model) {
        log.info("Creating chat model {}:{} ({})", p.name(), model, p.type());
        return factories.get(p.type()).create(p, model, p.entra() ? null : env.apply(p.apiKeyEnv()));
    }
}
