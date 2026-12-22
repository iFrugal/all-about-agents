package com.lazydevs.agents.providers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.sun.net.httpserver.HttpServer;

import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.ToolSpec;

/**
 * Checks the wire format against a local stand-in for Azure OpenAI and for an OpenAI-compatible server, so the
 * Azure path is verified before real credentials exist: deployment in the URL path, api-version, the api-key
 * header, tool definitions out and tool calls back.
 */
class ProviderRegistryTest {

    record Seen(String method, String path, String query, String apiKey, String auth, String body) {}

    HttpServer server;
    final List<Seen> seen = new CopyOnWriteArrayList<>();
    volatile String reply;
    volatile int status = 200;
    volatile String streamReply;

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            seen.add(new Seen(ex.getRequestMethod(), ex.getRequestURI().getPath(), ex.getRequestURI().getQuery(),
                    ex.getRequestHeaders().getFirst("api-key"), ex.getRequestHeaders().getFirst("Authorization"), body));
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
        var client = new SpringAiModelClient("azure:gpt5mini-prod", "gpt5mini-prod", registry.chatModel("azure:gpt5mini-prod"));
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

    static String chunk(String content, String usage) {
        return "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1766300000,\"model\":\"gpt-5-mini-2026-08-07\","
                + "\"choices\":[" + (content == null ? "" : "{\"index\":0,\"delta\":{\"content\":" + Json.write(Json.text(content)) + "}}") + "]"
                + (usage == null ? "" : ",\"usage\":" + usage) + "}\n\n";
    }

    @Test
    void openAiCompatibleModelsStreamTokensAndReportUsage() throws Exception {
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null);
        var registry = new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("LOCAL_KEY", "k-local")::get);
        streamReply = chunk("Refunds ", null) + chunk("take 5 ", null) + chunk("days.", null)
                + chunk(null, "{\"prompt_tokens\":30,\"completion_tokens\":6,\"total_tokens\":36}") + "data: [DONE]\n\n";
        var client = new SpringAiModelClient("local:llama-4", "llama-4", registry.chatModel("local:llama-4"));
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
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null);
        var registry = new ProviderRegistry(new ProviderProperties(List.of(cfg)), Map.of("LOCAL_KEY", "k-local")::get);
        // How OpenAI streams a tool call: the id and name first, then the arguments in fragments.
        streamReply = toolChunk("call_9", "kb_search", "") + toolChunk(null, null, "{\"que") + toolChunk(null, null, "ry\":\"refu")
                + toolChunk(null, null, "nds\"}")
                + "data: {\"id\":\"c1\",\"object\":\"chat.completion.chunk\",\"created\":1766300000,\"model\":\"m\",\"choices\":[{\"index\":0,\"delta\":{},\"finish_reason\":\"tool_calls\"}]}\n\n"
                + "data: [DONE]\n\n";
        var client = new SpringAiModelClient("local:llama-4", "llama-4", registry.chatModel("local:llama-4"));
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
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null);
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

    @Test
    void anyOpenAiCompatibleServerIsConfigurationOnly() {
        var cfg = new ProviderConfig("local", ProviderConfig.COMPATIBLE, url() + "/v1", "LOCAL_KEY", null, null, null, null, null);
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
        assertThatThrownBy(() -> new ProviderConfig("x", ProviderConfig.COMPATIBLE, "http://evil.example.com", "K", null, null, null, null, null).validate())
                .hasMessageContaining("https");
        assertThatThrownBy(() -> new ProviderConfig("x", ProviderConfig.OPENAI, null, "sk-live-123", null, null, null, null, null).validate())
                .hasMessageContaining("environment variable");
        var entra = new ProviderConfig("mi", ProviderConfig.AZURE, "https://x.openai.azure.com", null, "entra", null, null, null, null);
        entra.validate();
    }
}
