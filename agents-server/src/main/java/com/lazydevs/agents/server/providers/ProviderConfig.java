package com.lazydevs.agents.server.providers;

import java.time.Duration;
import java.util.List;

/**
 * One LLM provider, configured without secrets. Model ids elsewhere are "{name}:{model}", for example
 * "azure:gpt-5-mini" (the part after the colon is the deployment name on Azure, the model name elsewhere).
 *
 * <ul>
 *   <li>{@code type}: azure-openai, openai, openai-compatible (vLLM, Ollama, LiteLLM, Together, Groq, a gateway)
 *       or anthropic.</li>
 *   <li>{@code endpoint}: base URL; required for azure-openai and openai-compatible.</li>
 *   <li>{@code apiKeyEnv}: the NAME of the environment variable that holds the key. The key itself never goes
 *       in configuration, the database, traces or logs.</li>
 *   <li>{@code auth}: "key" (default) or "entra" (Azure only: managed identity, workload identity or az login,
 *       no key at all).</li>
 *   <li>{@code apiVersion}: Azure API version; leave empty for the provider default.</li>
 *   <li>{@code models}: optional allowlist; when set, only these models may be used through this provider.</li>
 * </ul>
 */
public record ProviderConfig(String name, String type, String endpoint, String apiKeyEnv, String auth, String apiVersion,
                             List<String> models, Integer timeoutSeconds, Integer maxRetries) {

    public static final String AZURE = "azure-openai";
    public static final String OPENAI = "openai";
    public static final String COMPATIBLE = "openai-compatible";
    public static final String ANTHROPIC = "anthropic";

    public ProviderConfig {
        models = models == null ? List.of() : List.copyOf(models);
    }

    public Duration timeout() {
        return Duration.ofSeconds(timeoutSeconds == null ? 60 : timeoutSeconds);
    }

    public int retries() {
        // The router does the fallback; one SDK retry covers a dropped connection.
        return maxRetries == null ? 1 : maxRetries;
    }

    public boolean entra() {
        return "entra".equalsIgnoreCase(auth);
    }

    public void validate() {
        if (name == null || !name.matches("[a-z][a-z0-9-]{0,30}")) throw new IllegalArgumentException("provider name must be lowercase letters, digits and '-'");
        if ("offline".equals(name) || "test".equals(name)) throw new IllegalArgumentException("provider name '" + name + "' is reserved");
        if (type == null || !type.matches("[a-z][a-z0-9-]{1,40}")) throw new IllegalArgumentException("provider " + name + ": type must be lowercase letters, digits and '-'");
        if ((AZURE.equals(type) || COMPATIBLE.equals(type)) && (endpoint == null || endpoint.isBlank())) {
            throw new IllegalArgumentException("provider " + name + ": endpoint is required for " + type);
        }
        if (endpoint != null && !endpoint.isBlank() && !endpoint.startsWith("https://") && !endpoint.matches("http://(localhost|127\\.0\\.0\\.1)(:\\d+)?(/.*)?")) {
            throw new IllegalArgumentException("provider " + name + ": endpoint must be https (plain http only for localhost)");
        }
        if (entra() && !AZURE.equals(type)) throw new IllegalArgumentException("provider " + name + ": auth entra is only for azure-openai");
        if (!entra() && (apiKeyEnv == null || !apiKeyEnv.matches("[A-Z][A-Z0-9_]{1,100}"))) {
            throw new IllegalArgumentException("provider " + name + ": apiKeyEnv must name an environment variable, such as AZURE_OPENAI_API_KEY");
        }
    }
}
