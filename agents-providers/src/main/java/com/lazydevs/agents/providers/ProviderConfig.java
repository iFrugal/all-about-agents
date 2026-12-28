package com.lazydevs.agents.providers;

import java.time.Duration;
import java.util.List;

import com.lazydevs.agents.eval.model.Usage;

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
 *   <li>{@code prices}: optional, what each model costs in dollars per million tokens. Nothing is assumed: the cost of
 *       a model without a price is reported as unknown. An entry with only a name and prices adds them to a built-in
 *       provider.</li>
 * </ul>
 */
public record ProviderConfig(String name, String type, String endpoint, String apiKeyEnv, String auth, String apiVersion,
                             List<String> models, Integer timeoutSeconds, Integer maxRetries, List<Price> prices) {

    /** Dollars per million input and output tokens of one model. */
    public record Price(String model, Double inputPerMillion, Double outputPerMillion) {
        public Usage usage(long inputTokens, long outputTokens) {
            return new Usage(inputTokens, outputTokens, (inputTokens * inputPerMillion + outputTokens * outputPerMillion) / 1_000_000);
        }
    }

    public static final String AZURE = "azure-openai";
    public static final String OPENAI = "openai";
    public static final String COMPATIBLE = "openai-compatible";
    public static final String ANTHROPIC = "anthropic";

    public ProviderConfig {
        models = models == null ? List.of() : List.copyOf(models);
        prices = prices == null ? List.of() : List.copyOf(prices);
    }

    /** Whether this only sets the prices of a provider that is defined elsewhere. */
    boolean pricesOnly() {
        return type == null && endpoint == null && apiKeyEnv == null && auth == null && apiVersion == null && models.isEmpty()
                && timeoutSeconds == null && maxRetries == null && !prices.isEmpty();
    }

    ProviderConfig withPrices(List<Price> p) {
        return new ProviderConfig(name, type, endpoint, apiKeyEnv, auth, apiVersion, models, timeoutSeconds, maxRetries, p);
    }

    /** The price of a model, or null when none is configured. */
    public Price price(String model) {
        return prices.stream().filter(p -> p.model().equals(model)).findFirst().orElse(null);
    }

    public Duration timeout() {
        return Duration.ofSeconds(timeoutSeconds == null ? 60 : timeoutSeconds);
    }

    public int retries() {
        // The router does the fallback; one retry covers a dropped connection or a server error (not a 429).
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
        for (Price p : prices) {
            if (p.model() == null || p.model().isBlank()) throw new IllegalArgumentException("provider " + name + ": a price needs its model");
            if (!amount(p.inputPerMillion()) || !amount(p.outputPerMillion())) {
                throw new IllegalArgumentException("provider " + name + ": the price of " + p.model()
                        + " needs inputPerMillion and outputPerMillion, in dollars and not negative");
            }
        }
    }

    private static boolean amount(Double d) {
        return d != null && d >= 0 && !d.isInfinite();
    }
}
