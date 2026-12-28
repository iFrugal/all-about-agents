package com.lazydevs.agents.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Function;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

import tools.jackson.databind.JsonNode;

import com.sun.net.httpserver.HttpServer;

import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.ToolSpec;

/**
 * Checks the wire format against a local stand-in for Azure OpenAI and for an OpenAI-compatible server, so the
 * Azure path is verified before real credentials exist: deployment in the URL path, api-version, the api-key
 * header, tool definitions out and tool calls back.
 */
@ExtendWith(OutputCaptureExtension.class)
class ProviderRegistryTest {

    record Seen(String method, String path, String query, String apiKey, String auth, String body) {}

    HttpServer server;
    final List<Seen> seen = new CopyOnWriteArrayList<>();
    volatile String reply;
    volatile int status = 200;
    volatile String streamReply;
    /** Request body to the error body of a 400, or null to accept the request. */
    volatile Function<JsonNode, String> rejects = b -> null;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.add(new Seen(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestURI().getQuery(),
                    ex.getRequestHeaders().getFirst("api-key"), ex.getRequestHeaders().getFirst("Authorization"), body));
            String rejection = rejects.apply(Json.parse(body));
            if (rejection != null) {
                byte[] error = rejection.getBytes(StandardCharsets.UTF_8);
                ex.getResponseHeaders().add("Content-Type", "application/json");
                ex.sendResponseHeaders(400, error.length);
                ex.getResponseBody().write(error);
                ex.close();
                return;
            }
            boolean streaming = body.contains("\"stream\":true") && streamReply != null;
            byte[] out = (streaming ? streamReply : reply).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", streaming ? "text/event-stream" : "application/json");
            if (status == 429) ex.getResponseHeaders().add("Retry-After", "1");
            ex.sendResponseHeaders(status, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    String url() {
        return "http://localhost:" + server.getAddress().getPort();
    }

    static String completion(String content, String toolCallsJson) {
        return """
                {"id":"chatcmpl-1","object":"chat.completion","created":1766300000,"model":"gpt-5-mini-2026-08-07",
                 "choices":[{"index":0,"finish_reason":"%s","message":{"role":"assistant","content":%s%s}}],
                 "usage":{"prompt_tokens":42,"completion_tokens":7,"total_tokens":49}}"""
                .formatted(toolCallsJson == null ? "stop" : "tool_calls", content == null ? "null" : Json.write(Json.text(content)),
                        toolCallsJson == null ? "" : ",\"tool_calls\":" + toolCallsJson);
    }

    @Test
    void azureFromEnvironmentSendsDeploymentApiVersionAndKey() throws Exception {
        Map<String, String> env = Map.of("AZURE_OPENAI_ENDPOINT", url(), "AZURE_OPENAI_API_KEY", "test-azure-key-123",
                "AZURE_OPENAI_DEPLOYMENTS", "gpt5mini-prod", "AZURE_OPENAI_API_VERSION", "2024-10-21");
        var registry = new ProviderRegistry(new ProviderProperties(List.of()), env::get);
        assertThat(registry.status()).filteredOn(s -> s.name().equals("azure")).singleElement()
                .satisfies(s -> assertThat(s.ready()).isTrue());

        // The LLM judge on Azure.
        reply = completion("{\"score\":0.9,\"reason\":\"good\"}", null);
        var judge = new SpringAiJudgeGateway(registry);
        var r = judge.complete(new JudgeRequest(new JudgeSpec("azure", "gpt5mini-prod", 0.0, 200), "sys", "prompt", "judge-prompt/1", null));
        assertThat(r.text()).contains("0.9");
        assertThat(r.reportedModel()).isEqualTo("gpt-5-mini-2026-08-07");
        Seen s = seen.get(0);
        assertThat(s.path()).isEqualTo("/openai/deployments/gpt5mini-prod/chat/completions");
        assertThat(s.query()).contains("api-version=2024-10-21");
        assertThat(s.apiKey()).isEqualTo("test-azure-key-123");

        // An agent turn with tools on Azure: definitions go out, tool calls come back, nothing runs inside Spring AI.
        reply = completion(null, "[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"kb_search\",\"arguments\":\"{\\\"query\\\":\\\"refunds\\\"}\"}}]");
        var client = new SpringAiModelClient("azure:gpt5mini-prod", "gpt5mini-prod", registry.chatModel("azure:gpt5mini-prod"), null);
        var out = client.complete(new ModelRequest(List.of(ChatMessage.system("s"), ChatMessage.user("u")),
                List.of(new ToolSpec("kb_search", "Search", Json.parse("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}"))), null, 0.0, 300));
        assertThat(out.toolCalls()).singleElement().satisfies(c -> {
            assertThat(c.name()).isEqualTo("kb_search");
            assertThat(c.arguments().path("query").asString()).isEqualTo("refunds");
        });
        assertThat(out.usage().inputTokens()).isEqualTo(42);
        assertThat(seen.get(1).body()).contains("\"kb_search\"");

        // Deployments outside the allowlist are refused before any call.
        assertThatThrownBy(() -> registry.chatModel("azure:other-deployment")).hasMessageContaining("allowed list");
    }

    @Test
    void everyProviderTypeGivesUpAfterItsTimeout() {
        rejects = b -> {
            try {
                Thread.sleep(4000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return null;
        };
        reply = completion("late", null);
        for (String type : List.of(ProviderConfig.OPENAI, ProviderConfig.AZURE, ProviderConfig.ANTHROPIC)) {
            var p = new ProviderConfig(type, type, url(), "KEY", null, null, List.of("m"), 1, 0, null);
            var registry = new ProviderRegistry(new ProviderProperties(List.of(p)), Map.of("KEY", "not-real")::get);
            var client = new SpringAiModelClient(type + ":m", "m", registry.chatModel(type + ":m"), null);
            long start = System.nanoTime();
            assertThatThrownBy(() -> client.complete(new ModelRequest(List.of(ChatMessage.user("u")), List.of(), null, null, 100)))
                    .as(type).isInstanceOfSatisfying(ModelException.class, e -> assertThat(e.kind()).as(type + ": " + e).isEqualTo(ModelException.Kind.TIMEOUT));
            assertThat((System.nanoTime() - start) / 1_000_000).as(type).isLessThan(3500);
        }
    }

    static String chunk(String content, String usage) {
        return "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1766300000,\"model\":\"gpt-5-mini-2026-08-07\","
                + "\"choices\":[" + (content == null ? "" : "{\"index\":0,\"delta\":{\"content\":" + Json.write(Json.text(content)) + "}}") + "]"
                + (usage == null ? "" : ",\"usage\":" + usage) + "}\n\n";
    }

    @Test
    void openAiCompatibleModelsStreamTokensAndReportUsage() throws Exception {
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null, null);
        var registry = new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("LOCAL_KEY", "k-local")::get);
        streamReply = chunk("Refunds ", null) + chunk("take 5 ", null) + chunk("days.", null)
                + chunk(null, "{\"prompt_tokens\":30,\"completion_tokens\":6,\"total_tokens\":36}") + "data: [DONE]\n\n";
        var client = new SpringAiModelClient("local:llama-4", "llama-4", registry.chatModel("local:llama-4"), null);
        List<String> deltas = new CopyOnWriteArrayList<>();
        var out = client.stream(new ModelRequest(List.of(ChatMessage.user("refunds?")), List.of(), null, 0.0, 100), deltas::add);
        assertThat(deltas).containsExactly("Refunds ", "take 5 ", "days.");
        assertThat(out.text()).isEqualTo("Refunds take 5 days.");
        assertThat(out.usage().outputTokens()).isEqualTo(6);
        assertThat(seen.get(0).body()).contains("\"stream\":true");
    }

    static String toolChunk(String id, String name, String argsPart) {
        String fn = (name == null ? "" : "\"name\":\"" + name + "\",") + "\"arguments\":" + Json.write(Json.text(argsPart));
        return "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1766300000,\"model\":\"m\","
                + "\"choices\":[{\"index\":0,\"delta\":{\"tool_calls\":[{\"index\":0," + (id == null ? "" : "\"id\":\"" + id + "\",\"type\":\"function\",")
                + "\"function\":{" + fn + "}}]}}]}\n\n";
    }

    @Test
    void streamedToolCallsArriveWholeEvenWhenTheProviderSendsThemInPieces() throws Exception {
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null, null);
        var registry = new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("LOCAL_KEY", "k-local")::get);
        // How OpenAI streams a tool call: the id and name first, then the arguments in fragments.
        streamReply = toolChunk("call_9", "kb_search", "") + toolChunk(null, null, "{\"que") + toolChunk(null, null, "ry\":\"refu")
                + toolChunk(null, null, "nds\"}")
                + "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1766300000,\"model\":\"m\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n"
                + "data: [DONE]\n\n";
        var client = new SpringAiModelClient("local:llama-4", "llama-4", registry.chatModel("local:llama-4"), null);
        var out = client.stream(new ModelRequest(List.of(ChatMessage.user("refunds?")),
                List.of(new ToolSpec("kb_search", "Search", Json.parse("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}"))), null, 0.0, 100),
                t -> {});
        assertThat(out.toolCalls()).singleElement().satisfies(c -> {
            assertThat(c.id()).isEqualTo("call_9");
            assertThat(c.name()).isEqualTo("kb_search");
            assertThat(c.arguments().path("query").asString()).isEqualTo("refunds");
        });
    }

    @Test
    void aProvider429IsClassifiedWithItsRetryAfterAndHoldsFurtherCalls() throws Exception {
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null, null);
        var registry = new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("LOCAL_KEY", "k-local")::get);
        status = 429;
        reply = "{\"error\":{\"message\":\"Rate limit reached\",\"type\":\"rate_limit_exceeded\"}}";
        var limiter = new com.lazydevs.agents.runtime.limit.InMemoryLlmRateLimiter(List.of(), null, java.time.Duration.ZERO);
        var catalog = new ModelCatalog(registry, limiter);
        var client = catalog.get("local:llama-4");
        var req = new ModelRequest(List.of(ChatMessage.user("hi")), List.of(), null, 0.0, 10);
        var first = org.assertj.core.api.Assertions.catchThrowableOfType(com.lazydevs.agents.runtime.model.ModelException.class, () -> client.complete(req));
        assertThat(first.kind()).isEqualTo(com.lazydevs.agents.runtime.model.ModelException.Kind.RATE_LIMITED);
        assertThat(first.retryAfter()).isEqualTo(java.time.Duration.ofSeconds(1));
        int calls = seen.size();
        // Held for the provider's Retry-After: refused without another request.
        var second = org.assertj.core.api.Assertions.catchThrowableOfType(com.lazydevs.agents.runtime.model.ModelException.class, () -> client.complete(req));
        assertThat(second.getMessage()).startsWith(com.lazydevs.agents.runtime.limit.InMemoryLlmRateLimiter.REFUSED);
        assertThat(seen).hasSize(calls);
    }

    static final String EMBEDDING = """
            {"object":"list","model":"text-embedding-3-small","data":[{"object":"embedding","index":0,"embedding":[0.25,-0.5,1.0]}],
             "usage":{"prompt_tokens":3,"total_tokens":3}}""";

    @Test
    void knowledgeBaseEmbeddingsComeFromOpenAiAndAzure() {
        reply = EMBEDDING;
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null, null);
        var registry = new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("LOCAL_KEY", "k-local")::get);
        var e = SpringAiEmbedder.of(registry, "local:text-embedding-3-small", 3);
        assertThat(e.id()).isEqualTo("local:text-embedding-3-small");
        assertThat(e.embed("refund policy")).containsExactly(0.25f, -0.5f, 1.0f);
        assertThat(seen.get(0).path()).isEqualTo("/v1/embeddings");
        assertThat(seen.get(0).auth()).isEqualTo("Bearer k-local");
        assertThat(seen.get(0).body()).contains("refund policy").contains("\"dimensions\":3");

        Map<String, String> env = Map.of("AZURE_OPENAI_ENDPOINT", url(), "AZURE_OPENAI_API_KEY", "test-azure-key-123",
                "AZURE_OPENAI_DEPLOYMENTS", "gpt5mini-prod,embed-small", "AZURE_OPENAI_API_VERSION", "2024-10-21");
        var azure = new ProviderRegistry(new ProviderProperties(List.of()), env::get);
        assertThat(SpringAiEmbedder.of(azure, "azure:embed-small", null).embed("x")).hasSize(3);
        Seen s = seen.get(1);
        assertThat(s.path()).isEqualTo("/openai/deployments/embed-small/embeddings");
        assertThat(s.query()).contains("api-version=2024-10-21");
        assertThat(s.apiKey()).isEqualTo("test-azure-key-123");

        // The same checks as chat models: unknown provider, a model outside the allowed list, a provider without embeddings.
        assertThatThrownBy(() -> SpringAiEmbedder.of(azure, "nope:m", null)).hasMessageContaining("unknown provider");
        assertThatThrownBy(() -> SpringAiEmbedder.of(azure, "azure:other", null)).hasMessageContaining("allowed list");
        var anthropic = new ProviderRegistry(new ProviderProperties(List.of(new ProviderConfig("claude", ProviderConfig.ANTHROPIC, null,
                "ANTHROPIC_API_KEY", null, null, null, null, null, null))), Map.of("ANTHROPIC_API_KEY", "k")::get);
        assertThatThrownBy(() -> SpringAiEmbedder.of(anthropic, "claude:any", null)).hasMessageContaining("no embedding models");
    }

    @Test
    void a429IsNotRetriedInsideTheCallButAServerErrorIs() throws Exception {
        var claude = new ProviderConfig("claude", ProviderConfig.ANTHROPIC, url(), "LOCAL_KEY", null, null, null, null, null, null);
        var anthropic = new ProviderRegistry(new ProviderProperties(List.of(claude)), Map.of("LOCAL_KEY", "k-local")::get);
        var req = new ModelRequest(List.of(ChatMessage.user("hi")), List.of(), null, null, 10);
        reply = "{\"error\":{\"message\":\"try later\",\"type\":\"some_error\"}}";
        for (var client : List.of(client(local(), "local:m"), client(anthropic, "claude:m"))) {
            for (int s : new int[] {429, 500}) {
                status = s;
                for (boolean streaming : new boolean[] {false, true}) {
                    seen.clear();
                    var e = org.assertj.core.api.Assertions.catchThrowableOfType(ModelException.class,
                            () -> { if (streaming) client.stream(req, t -> {}); else client.complete(req); });
                    assertThat(e.kind()).isEqualTo(s == 429 ? ModelException.Kind.RATE_LIMITED : ModelException.Kind.UNAVAILABLE);
                    assertThat(e.retryAfter()).isEqualTo(s == 429 ? java.time.Duration.ofSeconds(1) : null);
                    assertThat(seen).as(client.id() + " " + s + (streaming ? " streaming" : "")).hasSize(s == 429 ? 1 : 2);
                }
            }
        }
    }

    @Test
    void retryAfterIsReadInEveryFormProvidersUse() {
        assertThat(retryAfter("retry-after", "7")).isEqualTo(java.time.Duration.ofSeconds(7));
        assertThat(retryAfter("retry-after", "0")).isEqualTo(java.time.Duration.ZERO);
        assertThat(retryAfter("retry-after", "86400")).isEqualTo(java.time.Duration.ofDays(1));
        assertThat(retryAfter("retry-after", "soon")).isNull();
        assertThat(SpringAiModelClient.retryAfter(Map.of("retry-after-ms", List.of("250"), "retry-after", List.of("1"))::get)).isEqualTo(java.time.Duration.ofMillis(250));
        String date = java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME.format(java.time.ZonedDateTime.now(java.time.ZoneOffset.UTC).plusSeconds(100));
        assertThat(retryAfter("retry-after", date)).isBetween(java.time.Duration.ofSeconds(60), java.time.Duration.ofSeconds(100));
    }

    static java.time.Duration retryAfter(String name, String value) {
        return SpringAiModelClient.retryAfter(h -> h.equals(name) ? List.of(value) : List.of());
    }

    @Test
    void anAccountWithoutCreditIsNotJustBusy() {
        status = 429;
        reply = "{\"error\":{\"message\":\"You exceeded your current quota, please check your plan and billing details.\",\"code\":\"insufficient_quota\"}}";
        var e = org.assertj.core.api.Assertions.catchThrowableOfType(ModelException.class,
                () -> client(local(), "local:m").complete(new ModelRequest(List.of(ChatMessage.user("hi")), List.of(), null, null, 10)));
        assertThat(e.kind()).isEqualTo(ModelException.Kind.UNAVAILABLE);
    }

    @Test
    void anyOpenAiCompatibleServerIsConfigurationOnly() {
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null, null);
        var registry = new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("LOCAL_KEY", "k-local")::get);
        reply = completion("ok", null);
        var r = new SpringAiJudgeGateway(registry).complete(new JudgeRequest(new JudgeSpec("local", "llama-4", 0.0, 20), "s", "p", "v", null));
        assertThat(r.text()).isEqualTo("ok");
        assertThat(seen.get(0).path()).isEqualTo("/v1/chat/completions");
        assertThat(seen.get(0).auth()).isEqualTo("Bearer k-local");
        assertThat(seen.get(0).body()).contains("\"model\":\"llama-4\"");
    }

    @Test
    void missingKeysAndUnsafeConfigFailClearly() {
        var registry = new ProviderRegistry(new ProviderProperties(List.of()), Map.of("AZURE_OPENAI_ENDPOINT", "https://x.openai.azure.com")::get);
        assertThat(registry.status()).filteredOn(s -> s.name().equals("azure")).singleElement()
                .satisfies(s -> assertThat(s.problem()).contains("AZURE_OPENAI_API_KEY"));
        assertThatThrownBy(() -> registry.chatModel("azure:d")).hasMessageContaining("AZURE_OPENAI_API_KEY");
        assertThatThrownBy(() -> registry.chatModel("nope:m")).hasMessageContaining("unknown provider");
        assertThatThrownBy(() -> new ProviderConfig("x", ProviderConfig.COMPATIBLE, "http://evil.example.com", "K", null, null, null, null, null, null).validate())
                .hasMessageContaining("https");
        assertThatThrownBy(() -> new ProviderConfig("x", ProviderConfig.OPENAI, null, "sk-live-123", null, null, null, null, null, null).validate())
                .hasMessageContaining("environment variable");
        var entra = new ProviderConfig("mi", ProviderConfig.AZURE, "https://x.openai.azure.com", null, "entra", null, null, null, null, null);
        entra.validate();
    }

    static final String MAX_TOKENS_REJECTED = """
            {"error":{"message":"Unsupported parameter: 'max_tokens' is not supported with this model. Use 'max_completion_tokens' instead.",
             "type":"invalid_request_error","param":"max_tokens","code":"unsupported_parameter"}}""";
    static final String TEMPERATURE_REJECTED = """
            {"error":{"message":"Unsupported value: 'temperature' does not support 0 with this model. Only the default (1) value is supported.",
             "type":"invalid_request_error","param":"temperature","code":"unsupported_value"}}""";

    /** How reasoning models answer: one parameter is rejected at a time, max_tokens first. */
    static String reasoningModel(JsonNode body) {
        if (body.has("max_tokens")) return MAX_TOKENS_REJECTED;
        if (body.has("temperature") && body.path("temperature").asDouble() != 1.0) return TEMPERATURE_REJECTED;
        return null;
    }

    ProviderRegistry azure() {
        return new ProviderRegistry(new ProviderProperties(List.of()), Map.of("AZURE_OPENAI_ENDPOINT", url(), "AZURE_OPENAI_API_KEY", "test-azure-key-123",
                "AZURE_OPENAI_API_VERSION", "2024-10-21")::get);
    }

    ProviderRegistry local() {
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null, null);
        return new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("LOCAL_KEY", "k-local")::get);
    }

    static SpringAiModelClient client(ProviderRegistry registry, String id) {
        return new SpringAiModelClient(id, id.substring(id.indexOf(':') + 1), registry.chatModel(id), null);
    }

    JsonNode sent(int i) {
        return Json.parse(seen.get(i).body());
    }

    static JudgeRequest judge(String provider, String model) {
        return new JudgeRequest(new JudgeSpec(provider, model, 0.0, 200), "sys", "a-private-prompt", "judge-prompt/1", null);
    }

    static final ToolSpec KB_SEARCH = new ToolSpec("kb_search", "Search",
            Json.parse("{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\"}}}"));

    @Test
    void aJudgeWorksOnAModelThatRejectsMaxTokensAndTemperatureAndTheModelIsRemembered(CapturedOutput output) {
        rejects = ProviderRegistryTest::reasoningModel;
        reply = completion("{\"score\":0.9}", null);
        var gateway = new SpringAiJudgeGateway(azure());

        assertThat(gateway.complete(judge("azure", "any-name")).text()).contains("0.9");
        assertThat(seen).hasSize(3);
        assertThat(sent(0).path("max_tokens").asInt()).isEqualTo(200);
        assertThat(sent(1).has("max_tokens")).isFalse();
        assertThat(sent(1).path("max_completion_tokens").asInt()).isEqualTo(200);
        assertThat(sent(1).has("temperature")).isTrue();
        assertThat(sent(2).has("max_tokens")).isFalse();
        assertThat(sent(2).path("max_completion_tokens").asInt()).isEqualTo(200);
        assertThat(sent(2).has("temperature")).isFalse();
        assertThat(sent(2).path("messages")).isEqualTo(sent(0).path("messages"));
        assertThat(seen).allSatisfy(s -> {
            assertThat(s.path()).isEqualTo("/openai/deployments/any-name/chat/completions");
            assertThat(s.query()).contains("api-version=2024-10-21");
            assertThat(s.apiKey()).isEqualTo("test-azure-key-123");
        });

        // Right the first time from now on.
        gateway.complete(judge("azure", "any-name"));
        assertThat(seen).hasSize(4);
        assertThat(sent(3)).isEqualTo(sent(2));

        assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("azure:any-name"))).satisfiesExactly(
                l -> assertThat(l).contains("max_completion_tokens"),
                l -> assertThat(l).contains("temperature").contains("not reproducible"));
        assertThat(output.getAll()).doesNotContain("a-private-prompt").doesNotContain("test-azure-key-123");
    }

    @Test
    void anAgentKeepsItsToolsWhenParametersAreAdapted() throws Exception {
        rejects = ProviderRegistryTest::reasoningModel;
        reply = completion(null, "[{\"id\":\"call_1\",\"type\":\"function\",\"function\":{\"name\":\"kb_search\",\"arguments\":\"{\\\"query\\\":\\\"refunds\\\"}\"}}]");
        var out = client(azure(), "azure:any-name").complete(new ModelRequest(List.of(ChatMessage.user("u")), List.of(KB_SEARCH), null, 0.0, 300));
        assertThat(out.toolCalls()).singleElement().satisfies(c -> assertThat(c.name()).isEqualTo("kb_search"));
        assertThat(seen).hasSize(3);
        assertThat(sent(0).path("tools")).hasSize(1);
        assertThat(sent(2).path("tools")).isEqualTo(sent(0).path("tools"));
        assertThat(sent(2).path("max_completion_tokens").asInt()).isEqualTo(300);
    }

    @Test
    void streamingAdaptsRejectedParametersAndRemembersThem() throws Exception {
        rejects = ProviderRegistryTest::reasoningModel;
        streamReply = chunk("Refunds ", null) + chunk("take 5 days.", null)
                + chunk(null, "{\"prompt_tokens\":30,\"completion_tokens\":6,\"total_tokens\":36}") + "data: [DONE]\n\n";
        var client = client(local(), "local:any-name");
        var req = new ModelRequest(List.of(ChatMessage.user("refunds?")), List.of(KB_SEARCH), null, 0.0, 100);
        List<String> deltas = new CopyOnWriteArrayList<>();
        assertThat(client.stream(req, deltas::add).text()).isEqualTo("Refunds take 5 days.");
        assertThat(deltas).containsExactly("Refunds ", "take 5 days.");
        assertThat(seen).hasSize(3);
        assertThat(sent(2).path("stream").asBoolean()).isTrue();
        assertThat(sent(2).path("tools")).isEqualTo(sent(0).path("tools"));
        assertThat(sent(2).path("max_completion_tokens").asInt()).isEqualTo(100);
        assertThat(sent(2).has("max_tokens")).isFalse();

        client.stream(req, t -> {});
        assertThat(seen).hasSize(4);
        // What a stream learned also holds for plain calls on the same model.
        reply = completion("ok", null);
        client.complete(req);
        assertThat(seen).hasSize(5);
    }

    @Test
    void aGatewayThatOnlyPassesTheMessageOnIsUnderstood() throws Exception {
        // Gateways put the HTTP status in "code", as text or as a number, and lose "param".
        rejects = b -> b.has("max_tokens")
                ? "{\"error\":{\"message\":\"BadRequestError: Unsupported parameter: 'max_tokens' is not supported with this model.\",\"type\":null,\"param\":null,\"code\":\"400\"}}"
                : b.has("temperature") ? "{\"error\":{\"message\":\"Unsupported value: 'temperature' does not support 0 with this model.\",\"code\":400}}" : null;
        reply = completion("ok", null);
        var out = client(local(), "local:any-name").complete(new ModelRequest(List.of(ChatMessage.user("hi")), List.of(), null, 0.0, 100));
        assertThat(out.text()).isEqualTo("ok");
        assertThat(seen).hasSize(3);
    }

    @Test
    void otherBadRequestsAreNotRetried() {
        var req = new ModelRequest(List.of(ChatMessage.user("hi")), List.of(), null, 3.0, 100);
        for (String error : List.of(
                "{\"error\":{\"message\":\"This model's maximum context length is 8192 tokens.\",\"type\":\"invalid_request_error\",\"param\":\"messages\",\"code\":\"context_length_exceeded\"}}",
                // The right parameters, but a caller's mistake that must stay visible.
                "{\"error\":{\"message\":\"Invalid 'temperature': decimal above maximum value. Expected a value <= 2.\",\"type\":\"invalid_request_error\",\"param\":\"temperature\",\"code\":\"decimal_above_max_value\"}}",
                "{\"error\":{\"message\":\"max_tokens is too large: 100.\",\"type\":\"invalid_request_error\",\"param\":\"max_tokens\",\"code\":\"invalid_value\"}}",
                "{\"error\":{\"message\":\"Unsupported parameter: 'logprobs' is not supported with this model.\",\"type\":\"invalid_request_error\",\"param\":\"logprobs\",\"code\":\"unsupported_parameter\"}}",
                "{\"object\":\"error\",\"message\":\"bad request\",\"code\":400}")) {
            seen.clear();
            rejects = b -> error;
            var client = client(local(), "local:llama-4");
            var e = org.assertj.core.api.Assertions.catchThrowableOfType(ModelException.class, () -> client.complete(req));
            assertThat(e.kind()).isEqualTo(ModelException.Kind.BAD_REQUEST);
            assertThat(seen).hasSize(1);
            assertThatThrownBy(() -> client.stream(req, t -> {})).isInstanceOf(ModelException.class);
            assertThat(seen).hasSize(2);
        }
    }

    @Test
    void aServerThatKeepsRejectingIsNotRetriedForever() {
        rejects = b -> MAX_TOKENS_REJECTED;
        assertThatThrownBy(() -> new SpringAiJudgeGateway(local()).complete(judge("local", "m"))).hasMessageContaining("max_tokens");
        assertThat(seen).hasSize(2);
    }

    @Test
    void aServerThatAcceptsMaxTokensAndTemperatureSeesThemUnchanged(CapturedOutput output) {
        reply = completion("ok", null);
        var gateway = new SpringAiJudgeGateway(local());
        gateway.complete(judge("local", "llama-4"));
        gateway.complete(judge("local", "llama-4"));
        assertThat(seen).hasSize(2);
        for (int i = 0; i < 2; i++) {
            assertThat(sent(i).path("max_tokens").asInt()).isEqualTo(200);
            assertThat(sent(i).has("max_completion_tokens")).isFalse();
            assertThat(sent(i).path("temperature").asDouble(-1)).isZero();
        }
        assertThat(output.getAll()).doesNotContain("WARN");
    }

    @Test
    void concurrentFirstCallsAllSucceedAndWarnOnce(CapturedOutput output) throws Exception {
        rejects = ProviderRegistryTest::reasoningModel;
        reply = completion("ok", null);
        var gateway = new SpringAiJudgeGateway(local());
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Callable<String> call = () -> gateway.complete(judge("local", "any-name")).text();
            for (Future<String> f : pool.invokeAll(java.util.Collections.nCopies(16, call))) {
                assertThat(f.get()).isEqualTo("ok");
            }
        }
        assertThat(output.getAll().lines().filter(l -> l.contains("WARN") && l.contains("local:any-name"))).hasSize(2);
    }

    static ProviderConfig pricesFor(String name, ProviderConfig.Price... prices) {
        return new ProviderConfig(name, null, null, null, null, null, null, null, null, List.of(prices));
    }

    @Test
    void costComesFromTheConfiguredPriceAndIsUnknownWithoutOne() throws Exception {
        // Made-up prices. The entry has only a name and prices, so it adds them to the built-in provider.
        var registry = new ProviderRegistry(new ProviderProperties(List.of(pricesFor("azure", new ProviderConfig.Price("priced", 100.0, 1000.0)))),
                Map.of("AZURE_OPENAI_ENDPOINT", url(), "AZURE_OPENAI_API_KEY", "test-azure-key-123")::get);
        reply = """
                {"id":"c","object":"chat.completion","created":1,"model":"m","choices":[{"index":0,"finish_reason":"stop",
                 "message":{"role":"assistant","content":"ok"}}],"usage":{"prompt_tokens":2000,"completion_tokens":300,"total_tokens":2300}}""";
        var catalog = new ModelCatalog(registry);
        var req = new ModelRequest(List.of(ChatMessage.user("hi")), null, null, null, null);
        var priced = catalog.get("azure:priced").complete(req).usage();
        assertThat(priced.costUsd()).isEqualTo(0.5);
        assertThat(priced.costUnknown()).isFalse();
        var unpriced = catalog.get("azure:other").complete(req).usage();
        assertThat(unpriced.inputTokens()).isEqualTo(2000);
        assertThat(unpriced.costUnknown()).isTrue();
        assertThat(unpriced.costUsd()).isZero();
        assertThat(registry.status()).filteredOn(s -> s.name().equals("azure")).singleElement()
                .satisfies(s -> assertThat(s.pricedModels()).containsExactly("priced"));
    }

    @Test
    void aPriceMustBeComplete() {
        for (var p : List.of(new ProviderConfig.Price("m", 1.0, null), new ProviderConfig.Price("m", -1.0, 1.0), new ProviderConfig.Price("m", Double.NaN, 1.0))) {
            assertThatThrownBy(() -> new ProviderRegistry(new ProviderProperties(List.of(pricesFor("openai", p))), Map.<String, String>of()::get))
                    .hasMessageContaining("price of m");
        }
        assertThatThrownBy(() -> new ProviderRegistry(new ProviderProperties(List.of(pricesFor("nobody", new ProviderConfig.Price("m", 1.0, 1.0)))), Map.<String, String>of()::get))
                .hasMessageContaining("nobody");
    }

    @Test
    void nativeStructuredOutputAndReasoningEffortReachOpenAi() throws Exception {
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null, null);
        var registry = new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("LOCAL_KEY", "k-local")::get);
        var client = new SpringAiModelClient("local:gpt-5", "gpt-5", registry.chatModel("local:gpt-5"), null);
        reply = completion("{\"label\":\"refund\"}", null);
        var strict = Json.parse("{\"type\":\"object\",\"properties\":{\"label\":{\"type\":\"string\"}},\"required\":[\"label\"],\"additionalProperties\":false}");
        client.complete(new ModelRequest(List.of(ChatMessage.user("u")), List.of(), strict, null, null, "low"));
        JsonNode sent = Json.parse(seen.get(0).body());
        assertThat(sent.path("response_format").path("type").asString()).isEqualTo("json_schema");
        assertThat(sent.path("response_format").path("json_schema").path("strict").asBoolean()).isTrue();
        assertThat(sent.path("response_format").path("json_schema").path("schema").path("required").get(0).asString()).isEqualTo("label");
        assertThat(sent.path("reasoning_effort").asString()).isEqualTo("low");

        // A schema strict mode would refuse is still sent, best effort.
        var open = Json.parse("{\"type\":\"object\",\"properties\":{\"label\":{\"type\":\"string\"}}}");
        client.complete(new ModelRequest(List.of(ChatMessage.user("u")), List.of(), open, null, null));
        sent = Json.parse(seen.get(1).body());
        assertThat(sent.path("response_format").path("json_schema").path("strict").asBoolean(true)).isFalse();
        assertThat(sent.has("reasoning_effort")).isFalse();

        // JSON mode without a schema asks for any valid JSON; with neither, no response format is sent.
        client.complete(new ModelRequest(List.of(ChatMessage.user("Reply in JSON.")), List.of(), null, null, null, null, true));
        sent = Json.parse(seen.get(2).body());
        assertThat(sent.path("response_format").path("type").asString()).isEqualTo("json_object");
        client.complete(new ModelRequest(List.of(ChatMessage.user("u")), List.of(), null, null, null));
        assertThat(Json.parse(seen.get(3).body()).has("response_format")).isFalse();
    }

    @Test
    void nativeStructuredOutputAndEffortReachAnthropic() throws Exception {
        var cfg = new ProviderConfig("claude", ProviderConfig.ANTHROPIC, url(), "CLAUDE_KEY", null, null, null, null, null, null);
        var registry = new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("CLAUDE_KEY", "k-claude")::get);
        var client = new SpringAiModelClient("claude:model-x", "model-x", registry.chatModel("claude:model-x"), null);
        reply = """
                {"id":"msg_1","type":"message","role":"assistant","model":"model-x","content":[{"type":"text","text":"{\\"label\\":\\"refund\\"}"}],
                 "stop_reason":"end_turn","stop_sequence":null,"usage":{"input_tokens":12,"output_tokens":5}}""";
        var schema = Json.parse("{\"type\":\"object\",\"properties\":{\"label\":{\"type\":\"string\"}},\"required\":[\"label\"],\"additionalProperties\":false}");
        var out = client.complete(new ModelRequest(List.of(ChatMessage.user("u")), List.of(), schema, null, 200, "high"));
        assertThat(out.text()).contains("refund");
        JsonNode sent = Json.parse(seen.get(0).body());
        assertThat(sent.toString()).contains("json_schema").contains("\"label\"");
        assertThat(sent.path("output_config").path("effort").asString()).isEqualTo("high");
    }
}
