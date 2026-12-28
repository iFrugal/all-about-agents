package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.json.Json;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;

/**
 * Evals and calls against a provider that allows only a few requests in each short window and answers 429 to the rest,
 * the way an Azure deployment does. Everything goes through the HTTP API and the real provider client.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:ratelimited;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.llm.limits.max-wait=PT2S",
        "agents.llm.limits.eval-max-wait=PT60S",
        "agents.canary.tick-ms=3600000"})
class RateLimitedEvalTest {

    static final String ADMIN = "test-admin-token-123456";
    static final long WINDOW_MS = 1000;
    static final int PER_WINDOW = 5;
    static Path ws;
    static HttpServer provider;

    /** The requests of one model in the current window. */
    static final class Window {
        long started = System.nanoTime();
        int used;

        synchronized boolean admit() {
            long now = System.nanoTime();
            if (now - started >= WINDOW_MS * 1_000_000) {
                started = now;
                used = 0;
            }
            return ++used <= PER_WINDOW;
        }
    }

    static final Map<String, Window> windows = new ConcurrentHashMap<>();
    static final Map<String, AtomicInteger> refused = new ConcurrentHashMap<>();
    static final Map<String, AtomicInteger> answered = new ConcurrentHashMap<>();

    /** Models: "busy" refuses every call for a second, "exhausted" for two minutes, "down" is broken; others have the limit above. */
    @BeforeAll
    static void start() throws Exception {
        ws = Files.createTempDirectory("agents-ratelimited");
        Files.createDirectories(ws.resolve("datasets"));
        dataset("twenty", 20);
        dataset("twelve", 12);
        dataset("two", 2);
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.setExecutor(Executors.newVirtualThreadPerTaskExecutor());
        provider.createContext("/v1/chat/completions", x -> {
            JsonNode req = Json.parse(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String model = req.path("model").asString();
            int status = 200;
            if ("down".equals(model)) {
                status = 500;
            } else if ("busy".equals(model) || "exhausted".equals(model) || "exhausted-j".equals(model) || !windows.computeIfAbsent(model, m -> new Window()).admit()) {
                status = 429;
            }
            String body;
            if (status == 200) {
                answered.computeIfAbsent(model, m -> new AtomicInteger()).incrementAndGet();
                String text = req.path("messages").toString().contains("## Rubric") ? "{\"reasoning\":\"clear\",\"score\":1}" : "\"good\"";
                body = """
                        {"id":"c1","object":"chat.completion","created":1,"model":"%s","choices":[{"index":0,"finish_reason":"stop",
                         "message":{"role":"assistant","content":%s}}],"usage":{"prompt_tokens":100,"completion_tokens":10,"total_tokens":110}}"""
                        .formatted(model, Json.write(Json.text(text)));
            } else if (status == 429) {
                refused.computeIfAbsent(model, m -> new AtomicInteger()).incrementAndGet();
                x.getResponseHeaders().add("Retry-After", model.startsWith("exhausted") ? "120" : "1");
                body = "{\"error\":{\"code\":\"429\",\"message\":\"Requests have exceeded request rate limit of your current pricing tier.\"}}";
            } else {
                body = "{\"error\":{\"message\":\"The server had an error\"}}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(status, bytes.length);
            x.getResponseBody().write(bytes);
            x.close();
        });
        provider.start();
    }

    @AfterAll
    static void stop() {
        provider.stop(0);
    }

    static void dataset(String name, int n) throws Exception {
        var b = new StringBuilder();
        for (int i = 0; i < n; i++) b.append("{\"id\":\"c").append(i).append("\",\"input\":\"question ").append(i).append("\",\"expectations\":{\"says\":[\"good\"]}}\n");
        Files.writeString(ws.resolve("datasets/" + name + ".jsonl"), b);
    }

    static void config(String name, String dataset, String target, String more) throws Exception {
        Files.writeString(ws.resolve(name + ".yaml"), """
                name: %s
                dataset: datasets/%s.jsonl
                concurrency: 4
                target: %s
                scorers:
                  - {name: says, type: contains}
                """.formatted(name, dataset, target) + more);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "ratelimited");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
        // The provider is the local stand-in above, so any variable that is set will do as its key.
        r.add("agents.providers[0].name", () -> "local");
        r.add("agents.providers[0].type", () -> "openai-compatible");
        r.add("agents.providers[0].endpoint", () -> "http://127.0.0.1:" + provider.getAddress().getPort() + "/v1");
        r.add("agents.providers[0].apiKeyEnv", () -> "PATH");
    }

    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1" + path)).header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(60)).header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    JsonNode ok(String method, String path, String token, String body) throws Exception {
        var r = call(method, path, token, body);
        assertThat(r.statusCode()).as(method + " " + path + ": " + r.body()).isLessThan(300);
        return Json.parse(r.body());
    }

    /** An admin key for a tenant of its own, with an API-mode agent "echo" and an agentic one "worker" on the given model. */
    String tenant(String name, String model) throws Exception {
        String key = ok("POST", "/keys", ADMIN, "{\"tenant\":\"" + name + "\",\"name\":\"" + name + "\",\"role\":\"ADMIN\"}").path("key").asString();
        ok("POST", "/agents", key, """
                {"kind":"api","api":{"name":"echo","version":"1","instructions":"Answer.","outputSchema":{"type":"string"},"route":{"fallback":["%s"]}}}"""
                .formatted(model));
        ok("POST", "/agents", key, """
                {"kind":"agentic","agent":{"name":"worker","version":"1","instructions":"Work.","route":{"fallback":["%s"]},"tools":[]}}"""
                .formatted(model));
        return key;
    }

    JsonNode run(String key, String config) throws Exception {
        String job = ok("POST", "/runs", key, "{\"config\":\"" + config + ".yaml\"}").path("id").asString();
        for (int i = 0; i < 1200; i++) {
            JsonNode j = ok("GET", "/runs/" + job, key, null);
            if ("failed".equals(j.path("status").asString())) throw new AssertionError(j.toString());
            if ("done".equals(j.path("status").asString())) return ok("GET", "/experiments/" + j.path("experimentId").asString(), key, null);
            Thread.sleep(50);
        }
        throw new AssertionError("the run did not finish");
    }

    JsonNode results(String key, JsonNode run) throws Exception {
        return ok("GET", "/experiments/" + run.path("id").asString() + "/results", key, null);
    }

    @Test
    void anEvalLargerThanTheProvidersLimitFinishesWithoutErrors() throws Exception {
        config("twenty", "twenty", "{type: agent, retries: 0, options: {agent: echo}}", "");
        String key = tenant("windowed", "local:windowed");
        JsonNode r = run(key, "twenty");
        assertThat(r.at("/summary/errors").asInt()).as(results(key, r).toString()).isZero();
        assertThat(r.at("/summary/passed").asInt()).isEqualTo(20);
        assertThat(refused.get("windowed").get()).as("the provider refused some calls").isPositive();
        assertThat(answered.get("windowed").get()).as("each case was answered once").isEqualTo(20);
        // A refused call costs nothing.
        assertThat(ok("GET", "/usage", key, null).at("/days/0/inputTokens").asInt()).isEqualTo(2000);
        // Waits are on the trace of the case that waited.
        assertThat(results(key, r).toString()).contains("rate_limited: ").contains("waited");
    }

    @Test
    void agenticRunsAndTheJudgeWaitToo() throws Exception {
        config("judged", "twelve", "{type: agent, retries: 0, options: {agent: worker}}", """
                  - {name: clear, type: llm_judge, config: {rubric: "Is it clear?"}}
                judge: {provider: local, model: windowed-both}
                """);
        String key = tenant("judged", "local:windowed-both");
        JsonNode r = run(key, "judged");
        assertThat(r.at("/summary/errors").asInt()).as(results(key, r).toString()).isZero();
        assertThat(r.at("/summary/scorerErrors").size()).as(r.toString()).isZero();
        assertThat(refused.get("windowed-both").get()).isPositive();
        assertThat(answered.get("windowed-both").get()).isEqualTo(24);
    }

    @Test
    void everyJudgeOfAnEnsembleWaitsAndOneThatGivesUpIsAnError() throws Exception {
        config("ensemble", "twelve", "{type: agent, retries: 0, options: {agent: worker}}", """
                  - {name: pair, type: llm_judge, config: {rubric: "Is it clear?", judges: [{provider: local, model: windowed-a}, {provider: local, model: windowed-b}]}}
                  - {name: most, type: llm_judge, config: {rubric: "Is it right?", judges: [{provider: local, model: windowed-a}, {provider: local, model: windowed-b}, {provider: local, model: exhausted-j}]}}
                  - {name: few, type: llm_judge, config: {rubric: "Is it kind?", judges: [{provider: local, model: windowed-a}, {provider: local, model: exhausted-j}, {provider: local, model: down}]}}
                """);
        String key = tenant("ensemble", "local:windowed-worker");
        JsonNode r = run(key, "ensemble");
        assertThat(r.at("/summary/errors").asInt()).as(results(key, r).toString()).isZero();
        assertThat(refused.get("windowed-a").get()).isPositive();
        assertThat(answered.get("windowed-b").get()).isEqualTo(24);
        // Only the ensemble with too few verdicts failed, and it is counted per case.
        assertThat(r.at("/summary/scorerErrors").propertyNames()).containsExactly("few");
        assertThat(r.at("/summary/scorerErrors/few/errors").asInt()).isEqualTo(12);
        assertThat(r.at("/summary/scorerMeans/pair").asDouble()).isEqualTo(1.0);
        assertThat(r.at("/summary/scorerMeans/most").asDouble()).as("no score of 0 for the judge that gave up").isEqualTo(1.0);
    }

    @Test
    void anErroredCaseSaysWhyAndKeepsTheCallsItMade() throws Exception {
        config("exhausted", "two", "{type: agent, options: {agent: echo}}", "");
        String key = tenant("exhausted", "local:exhausted");
        JsonNode r = run(key, "exhausted");
        assertThat(r.at("/summary/errors").asInt()).isEqualTo(2);
        JsonNode trace = results(key, r).get(0).path("trace");
        assertThat(trace.path("error").asString()).startsWith("rate limited by local:exhausted").containsPattern("needs 1[12][0-9] s");
        assertThat(trace.path("spans").toString()).contains("chat local:exhausted").contains("rate_limited: ");
        // Asked to stay away for two minutes, the platform did: no retries on either level.
        assertThat(refused.get("exhausted").get()).isLessThanOrEqualTo(2);
    }

    @Test
    void anOutageIsNamedInTheCaseError() throws Exception {
        config("down", "two", "{type: agent, retries: 0, options: {agent: echo}}", "");
        String key = tenant("down", "local:down");
        assertThat(results(key, run(key, "down")).get(0).at("/trace/error").asString())
                .contains("every model in the route failed: local:down: unavailable").contains("The server had an error");
    }

    @Test
    void aCallFromAProductWaitsOnlyShortly() throws Exception {
        String key = tenant("busy", "local:busy");
        long start = System.nanoTime();
        var res = call("POST", "/agents/echo/invoke", key, "{\"prompt\":\"hello\"}");
        long ms = (System.nanoTime() - start) / 1_000_000;
        assertThat(res.body()).containsPattern("rate limited by local:busy after waiting [12] s").contains("pricing tier");
        assertThat(ms).as("at most two seconds of waiting, with room for a slow machine").isBetween(900L, 15_000L);
        assertThat(refused.get("busy").get()).as("it tried again, but not in a tight loop").isBetween(2, 4);
    }
}
