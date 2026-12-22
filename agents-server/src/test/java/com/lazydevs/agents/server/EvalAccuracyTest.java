package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.IntFunction;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;

/**
 * What a run, a comparison, a promoted trace and the usage report say must be true: broken scorers and errored cases
 * are reported, an improvement is not a drop, a promoted case can run again, and each call is counted once. Everything
 * goes through the HTTP API, with scripted models, a judge that can be broken, and a local stand-in for a provider.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:accuracy;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.limits.case-runs-per-day=200",
        "agents.canary.tick-ms=3600000"})
@ExtendWith(OutputCaptureExtension.class)
class EvalAccuracyTest {

    static final String ADMIN = "test-admin-token-123456";
    static final String SECRET = "sk-ant-api03-abcdefghijklmnopqrstuvwxyz0123";
    static Path ws;
    static HttpServer provider;

    /** The model "broken" fails on every call, the way a judge deployment that rejects a parameter does. */
    @TestConfiguration
    static class Judges {
        @Bean @Primary JudgeGateway breakableJudge() {
            var offline = new OfflineJudge();
            return r -> {
                if ("broken".equals(r.judge().model())) {
                    throw new IllegalStateException("HTTP 400: temperature is not supported, key " + SECRET);
                }
                return offline.complete(r);
            };
        }
    }

    @BeforeAll
    static void start() throws Exception {
        ws = Files.createTempDirectory("agents-accuracy");
        Files.createDirectories(ws.resolve("datasets"));
        dataset("ten", 10);
        dataset("forty", 40);
        config("plain-ten", "ten", "");
        config("plain-forty", "forty", "");
        config("broken-judge", "ten", "  - {name: summary, type: llm_judge, config: {rubric: \"Is it clear?\"}}\n");
        config("broken-scorer", "ten", "  - {name: shape, type: json_schema}\n");
        sameOutput("promoted", "echo");
        sameOutput("worker", "worker");
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/chat/completions", x -> {
            String model = Json.parse(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)).path("model").asString();
            byte[] body = """
                    {"id":"c1","object":"chat.completion","created":1,"model":"%s","choices":[{"index":0,"finish_reason":"stop",
                     "message":{"role":"assistant","content":"\\"good\\""}}],"usage":{"prompt_tokens":1000,"completion_tokens":500,"total_tokens":1500}}"""
                    .formatted(model).getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            x.sendResponseHeaders(200, body.length);
            x.getResponseBody().write(body);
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
        for (int i = 0; i < n; i++) b.append("{\"id\":\"c").append(i).append("\",\"input\":\"question #").append(i).append("#\",\"expectations\":{\"says\":[\"good\"]}}\n");
        Files.writeString(ws.resolve("datasets/" + name + ".jsonl"), b);
    }

    static void config(String name, String dataset, String moreScorers) throws Exception {
        Files.writeString(ws.resolve(name + ".yaml"), """
                name: %s
                dataset: datasets/%s.jsonl
                experimentThreshold: 0.5
                target: {type: agent, retries: 0, options: {agent: echo}}
                judge: {provider: test, model: broken}
                scorers:
                  - {name: says, type: contains}
                """.formatted(name, dataset) + moreScorers);
    }

    /** A config for cases promoted with "exactly the same output". */
    static void sameOutput(String name, String agent) throws Exception {
        Files.writeString(ws.resolve(name + ".yaml"), """
                name: %s
                dataset: datasets/%s.jsonl
                target: {type: agent, retries: 0, options: {agent: %s}}
                scorers:
                  - {name: exact, type: exact}
                """.formatted(name, name, agent));
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "accuracy");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
        // The provider is the local stand-in above, so any variable that is set will do as its key.
        r.add("agents.providers[0].name", () -> "local");
        r.add("agents.providers[0].type", () -> "openai-compatible");
        r.add("agents.providers[0].endpoint", () -> "http://127.0.0.1:" + provider.getAddress().getPort() + "/v1");
        r.add("agents.providers[0].apiKeyEnv", () -> "PATH");
        r.add("agents.providers[0].prices[0].model", () -> "made-up");
        r.add("agents.providers[0].prices[0].inputPerMillion", () -> "11");
        r.add("agents.providers[0].prices[0].outputPerMillion", () -> "22");
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    @Autowired TraceStore traces;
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

    /** An admin key for a tenant of its own, which has an agent "echo" on the given model. */
    String tenant(String name, String model) throws Exception {
        String key = ok("POST", "/keys", ADMIN, "{\"tenant\":\"" + name + "\",\"name\":\"" + name + "\",\"role\":\"ADMIN\"}").path("key").asString();
        ok("POST", "/agents", key, """
                {"kind":"api","api":{"name":"echo","version":"1","instructions":"Answer.","callerInstructions":true,"outputSchema":{"type":"string"},
                  "route":{"fallback":["%s"],"breakerFailures":1000}}}""".formatted(model));
        return key;
    }

    /** Answers by case number; null means the provider refuses the call. */
    void model(String id, IntFunction<String> answers) {
        catalog.register(new ScriptedModel(id, r -> {
            String[] parts = r.messages().get(1).content().split("#");
            String a = answers.apply(parts.length < 2 ? -1 : Integer.parseInt(parts[1]));
            if (a == null) throw new ModelException(ModelException.Kind.UNAVAILABLE, "overloaded");
            return new ModelReply("\"" + a + "\"", List.of(), new Usage(10, 2, 0), id, null);
        }));
    }

    JsonNode run(String key, String config) throws Exception {
        String job = ok("POST", "/runs", key, "{\"config\":\"" + config + ".yaml\"}").path("id").asString();
        for (int i = 0; i < 300; i++) {
            JsonNode j = ok("GET", "/runs/" + job, key, null);
            if ("failed".equals(j.path("status").asString())) throw new AssertionError(j.toString());
            if ("done".equals(j.path("status").asString())) return ok("GET", "/experiments/" + j.path("experimentId").asString(), key, null);
            Thread.sleep(50);
        }
        throw new AssertionError("the run did not finish");
    }

    static String id(JsonNode run) {
        return run.path("id").asString();
    }

    @Test
    void aJudgeThatAlwaysFailsIsReportedOnTheRunAndInTheList() throws Exception {
        model("test:judged", i -> "good");
        String key = tenant("judged", "test:judged");
        JsonNode r = run(key, "broken-judge");
        // The judge is not calibrated, so it is advisory: the cases still pass.
        assertThat(r.path("passed").asBoolean()).isTrue();
        assertThat(r.at("/summary/errors").asInt()).isZero();
        JsonNode judge = r.at("/summary/scorerErrors/summary");
        assertThat(judge.path("errors").asInt()).isEqualTo(10);
        assertThat(judge.path("runs").asInt()).isEqualTo(10);
        assertThat(judge.path("example").asString()).contains("temperature is not supported").doesNotContain(SECRET);
        assertThat(ok("GET", "/experiments", key, null).get(0).path("scorerErrors").asInt()).isEqualTo(10);
        assertThat(call("GET", "/experiments/" + id(r) + "/results", key, null).body()).doesNotContain(SECRET);
    }

    @Test
    void aScorerThatCountsAndFailsMakesTheCaseAnErrorAndBlocksTheGate() throws Exception {
        model("test:scored", i -> "good");
        String key = tenant("scored", "test:scored");
        JsonNode r = run(key, "broken-scorer");
        assertThat(r.at("/summary/errors").asInt()).isEqualTo(10);
        assertThat(r.at("/summary/failed").asInt()).isZero();
        assertThat(r.path("passed").asBoolean()).isFalse();
        assertThat(ok("GET", "/experiments/" + id(r) + "/results", key, null).get(0).path("outcome").asString()).isEqualTo("error");
        assertThat(call("POST", "/gate", key, "{\"config\":\"broken-scorer.yaml\"}").statusCode()).isEqualTo(409);
    }

    @Test
    void anImprovementIsNeverReportedAlertedOrGatedAsADrop() throws Exception {
        model("test:better", i -> i < 12 ? "bad" : "good");
        String key = tenant("better", "test:better");
        String base = id(run(key, "plain-forty"));
        ok("PUT", "/baselines/prod", key, "{\"experimentId\":\"" + base + "\"}");
        model("test:better", i -> "good");
        String now = id(run(key, "plain-forty"));

        JsonNode c = ok("GET", "/compare?baseline=" + base + "&current=" + now, key, null);
        assertThat(c.path("alert").asBoolean()).isFalse();
        assertThat(c.path("verdict").asString()).isEqualTo("IMPROVED");
        assertThat(c.path("headline").asString()).contains("70.0% -> 100.0%").doesNotContainIgnoringCase("drift");
        assertThat(call("GET", "/experiments/" + now + "/report?baseline=" + base, key, null).body()).doesNotContain("lead bad");

        ok("PUT", "/schedules/nightly", key, "{\"configPath\":\"plain-forty.yaml\",\"baseline\":\"prod\",\"cron\":\"0 0 6 * * *\"}");
        assertThat(ok("POST", "/schedules/nightly/run", key, null).path("alert").asBoolean()).isFalse();
        assertThat(ok("GET", "/alerts", key, null).size()).isZero();
        assertThat(call("POST", "/gate", key, "{\"config\":\"plain-forty.yaml\",\"baseline\":\"prod\"}").statusCode()).isEqualTo(200);
    }

    @Test
    void erroredCasesAreCountedApartFromWrongAnswers() throws Exception {
        model("test:limited", i -> "good");
        String key = tenant("limited", "test:limited");
        String base = id(run(key, "plain-forty"));
        ok("PUT", "/baselines/prod", key, "{\"experimentId\":\"" + base + "\"}");

        // 6 of 40 (15%) errored: the other 34 can still be compared, and none of them got worse.
        model("test:limited", i -> i < 6 ? null : "good");
        JsonNode few = ok("GET", "/compare?baseline=" + base + "&current=" + id(run(key, "plain-forty")), key, null);
        assertThat(few.path("regressed").size()).as(few.toString()).isZero();
        assertThat(few.path("verdict").asString()).as(few.toString()).isEqualTo("NONE");
        assertThat(few.path("baselineErrors").asInt()).isZero();
        assertThat(few.path("currentErrors").asInt()).isEqualTo(6);
        assertThat(few.path("errored").size()).isEqualTo(6);
        assertThat(few.path("headline").asString()).contains("100.0% -> 100.0%").contains("errored");
        // Leaving errors out must not open the gate: with them counted, this is a significant drop, and it stays blocked.
        assertThat(call("POST", "/gate", key, "{\"config\":\"plain-forty.yaml\",\"baseline\":\"prod\"}").statusCode()).isEqualTo(409);

        // 20 of 40 errored: too many to say "no drift".
        model("test:limited", i -> i < 20 ? null : "good");
        ok("PUT", "/schedules/nightly", key, "{\"configPath\":\"plain-forty.yaml\",\"baseline\":\"prod\",\"cron\":\"0 0 6 * * *\"}");
        JsonNode o = ok("POST", "/schedules/nightly/run", key, null);
        assertThat(o.path("verdict").asString()).isEqualTo("INCONCLUSIVE");
        assertThat(o.path("alert").asBoolean()).isFalse();
        assertThat(o.path("headline").asString()).startsWith("Could not check").contains("20 of 40");
        assertThat(o.path("flipped").size()).isZero();
        assertThat(ok("GET", "/alerts", key, null).get(0).path("headline").asString()).startsWith("Could not check");
    }

    @Test
    void aPromotedApiTraceCanBeRunAgain() throws Exception {
        var seen = new CopyOnWriteArrayList<String>();
        catalog.register(new ScriptedModel("test:promoted", r -> {
            seen.add(r.messages().get(0).content() + "\n" + r.messages().get(1).content());
            return new ModelReply("\"good\"", List.of(), new Usage(10, 2, 0), "p", null);
        }));
        String key = tenant("promoted", "test:promoted");
        String trace = ok("POST", "/agents/echo/invoke", key, "{\"prompt\":\"Classify the message\",\"instructions\":\"Be brief\","
                + "\"data\":{\"message\":\"mail me at jo@example.com, my key is " + SECRET + "\"}}").path("requestId").asString();
        JsonNode c = ok("POST", "/traces/" + trace + "/promote", key, "{\"dataset\":\"datasets/promoted.jsonl\",\"caseId\":\"p1\",\"expect\":[\"end_state\",\"output\"]}");
        assertThat(c.at("/input/prompt").asString()).isEqualTo("Classify the message");
        assertThat(c.at("/input/instructions").asString()).isEqualTo("Be brief");
        assertThat(c.path("expectations").has("end_state")).as("none was recorded").isFalse();
        assertThat(c.at("/input/data/message").asString()).startsWith("mail me at [EMAIL]");
        assertThat(call("GET", "/traces/" + trace, key, null).body()).contains("Classify the message")
                .doesNotContain("jo@example.com").doesNotContain(SECRET);
        assertThat(Files.readString(ws.resolve("datasets/promoted.jsonl"))).doesNotContain("jo@example.com").doesNotContain(SECRET);

        assertThat(run(key, "promoted").at("/summary/passRate").asDouble()).isEqualTo(1.0);
        assertThat(seen.get(1)).contains("Classify the message").contains("Be brief").contains("mail me at [EMAIL]");
    }

    @Test
    void aPromotedAgenticRunCanBeRunAgain() throws Exception {
        var seen = new CopyOnWriteArrayList<String>();
        catalog.register(new ScriptedModel("test:worker", r -> {
            seen.add(r.messages().get(1).content());
            return new ModelReply("done", List.of(), new Usage(10, 2, 0), "w", null);
        }));
        String key = tenant("worker", "test:worker");
        ok("POST", "/agents", key, """
                {"kind":"agentic","agent":{"name":"worker","version":"1","instructions":"Work.","route":{"fallback":["test:worker"]},"tools":[]}}""");
        String run = ok("POST", "/agents/worker/runs", key, "{\"task\":\"Write to jo@example.com with key " + SECRET + "\"}").path("runId").asString();
        JsonNode state = ok("GET", "/agent-runs/" + run, key, null);
        for (int i = 0; i < 200 && state.path("traceId").asString("").isEmpty(); i++) {
            Thread.sleep(50);
            state = ok("GET", "/agent-runs/" + run, key, null);
        }
        JsonNode c = ok("POST", "/traces/" + state.path("traceId").asString() + "/promote", key, "{\"dataset\":\"datasets/worker.jsonl\",\"caseId\":\"w1\",\"expect\":[\"output\"]}");
        assertThat(c.path("input").asString()).startsWith("Write to [EMAIL] with key").doesNotContain(SECRET);
        assertThat(run(key, "worker").at("/summary/passRate").asDouble()).isEqualTo(1.0);
        assertThat(seen.get(1)).isEqualTo(c.path("input").asString());
    }

    @Test
    void anEvalResultDoesNotStoreTheRawInputEither() throws Exception {
        catalog.register(new ScriptedModel("test:private", r -> new ModelReply("\"good\"", List.of(), new Usage(10, 2, 0), "p", null)));
        String key = tenant("private", "test:private");
        Files.writeString(ws.resolve("datasets/private.jsonl"), "{\"id\":\"c1\",\"input\":{\"prompt\":\"Who is this?\",\"data\":{\"message\":\"jo@example.com "
                + SECRET + "\"}},\"expectations\":{\"says\":[\"good\"]}}\n");
        config("private", "private", "");
        String results = call("GET", "/experiments/" + id(run(key, "private")) + "/results", key, null).body();
        assertThat(results).contains("Who is this?").contains("[EMAIL]").doesNotContain("jo@example.com").doesNotContain(SECRET);
    }

    @Test
    void aTraceWithoutARecordedInputIsNotPromoted() throws Exception {
        String key = tenant("older", "test:older");
        var now = Instant.now();
        // What agents stored before inputs were recorded: nothing on the root, and a step whose input is not the agent's.
        var root = new Span("root", null, Span.AGENT, "invoke_agent echo@1", null, null, now, now, null, null, null);
        var step = new Span("s1", "root", Span.TOOL, "execute_tool lookup", Json.parse("{\"id\":7}"), null, now, now, null, null, null);
        String id = traces.save("older", "agent-echo", "req_1", new Trace(Trace.SCHEMA_VERSION, "req_1", 1, "echo@1", Trace.OK, null, Json.text("good"),
                List.of(), null, ModelInfo.UNKNOWN, Usage.ZERO, now, now, List.of(root, step), List.of()), null);
        var r = call("POST", "/traces/" + id + "/promote", key, "{\"dataset\":\"datasets/older.jsonl\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(400);
        assertThat(r.body()).contains("did not record its input");
        assertThat(ws.resolve("datasets/older.jsonl")).doesNotExist();
    }

    @Test
    void anEvalOnAnAgentIsCountedOnce() throws Exception {
        model("test:metered", i -> "good");
        String key = tenant("metered", "test:metered");
        run(key, "plain-ten");
        JsonNode day = ok("GET", "/usage", key, null).at("/days/0");
        assertThat(day.path("runs").asInt()).isEqualTo(1);
        assertThat(day.path("caseRuns").asInt()).isEqualTo(10);
        assertThat(day.path("inputTokens").asInt()).isEqualTo(100);
        assertThat(day.path("outputTokens").asInt()).isEqualTo(20);
        assertThat(day.path("agentCalls").asInt(-1)).isZero();

        // A call from a product is an agent call, not an eval run.
        ok("POST", "/agents/echo/invoke", key, "{\"prompt\":\"hello\"}");
        day = ok("GET", "/usage", key, null).at("/days/0");
        assertThat(day.path("runs").asInt()).isEqualTo(1);
        assertThat(day.path("caseRuns").asInt()).isEqualTo(10);
        assertThat(day.path("agentCalls").asInt()).isEqualTo(1);
        assertThat(day.path("inputTokens").asInt()).isEqualTo(110);
    }

    @Test
    void usageOfOtherTargetsIsCountedOnceToo() throws Exception {
        model("test:others", i -> "good");
        String key = tenant("others", "test:others");
        // An agent behind HTTP reports its own tokens; nothing else on the platform has seen them.
        Files.writeString(ws.resolve("http.yaml"), """
                name: http
                dataset: datasets/ten.jsonl
                target:
                  type: http
                  url: http://127.0.0.1:%d/v1/chat/completions
                  request: {model: theirs, question: "{{input}}"}
                  response: {output: /choices/0/message/content, inputTokens: /usage/prompt_tokens, outputTokens: /usage/completion_tokens}
                scorers:
                  - {name: says, type: contains}
                """.formatted(provider.getAddress().getPort()));
        assertThat(run(key, "http").at("/summary/passed").asInt()).isEqualTo(10);
        JsonNode day = ok("GET", "/usage", key, null).at("/days/0");
        assertThat(day.path("runs").asInt()).isEqualTo(1);
        assertThat(day.path("caseRuns").asInt()).isEqualTo(10);
        assertThat(day.path("inputTokens").asInt()).isEqualTo(10_000);
        assertThat(day.path("outputTokens").asInt()).isEqualTo(5_000);

        // Scoring a stored trace of an agent call: the call was counted when it was made.
        String call = ok("POST", "/agents/echo/invoke", key, "{\"prompt\":\"hello\"}").path("requestId").asString();
        Files.writeString(ws.resolve("datasets/stored.jsonl"), "{\"id\":\"" + call + "\",\"input\":\"hello\",\"expectations\":{\"says\":[\"good\"]}}\n");
        Files.writeString(ws.resolve("stored.yaml"), """
                name: stored
                dataset: datasets/stored.jsonl
                target: {type: traces, options: {source: agent-echo}}
                scorers:
                  - {name: says, type: contains}
                """);
        assertThat(run(key, "stored").at("/summary/passed").asInt()).isEqualTo(1);
        day = ok("GET", "/usage", key, null).at("/days/0");
        assertThat(day.path("runs").asInt()).isEqualTo(2);
        assertThat(day.path("caseRuns").asInt()).isEqualTo(11);
        assertThat(day.path("agentCalls").asInt()).isEqualTo(1);
        assertThat(day.path("inputTokens").asInt()).isEqualTo(10_010);
    }

    @Test
    void theDailyLimitIsReachedAtItsValueAndNotAtHalf() throws Exception {
        model("test:quota", i -> "good");
        String key = tenant("quota", "test:quota");
        // The limit is 200 a day: five runs of 40 cases fit, and nothing after them does.
        for (int i = 0; i < 5; i++) assertThat(run(key, "plain-forty").at("/summary/passed").asInt()).isEqualTo(40);
        assertThat(call("POST", "/agents/echo/invoke", key, "{\"prompt\":\"one more\"}").statusCode()).isEqualTo(429);
        assertThat(call("POST", "/gate", key, "{\"config\":\"plain-ten.yaml\"}").statusCode()).isEqualTo(429);
    }

    @Test
    void costIsUnknownWithoutAPrice() throws Exception {
        String key = tenant("unpriced", "local:no-price");
        JsonNode res = ok("POST", "/agents/echo/invoke", key, "{\"prompt\":\"hello\"}");
        assertThat(res.at("/usage/inputTokens").asInt()).isEqualTo(1000);
        assertThat(res.at("/usage/costUnknown").asBoolean()).isTrue();
        assertThat(run(key, "plain-ten").at("/summary/costUnknown").asBoolean()).isTrue();
        assertThat(ok("GET", "/usage", key, null).at("/days/0/costUnknown").asBoolean()).isTrue();
        String trace = res.path("requestId").asString();
        assertThat(ok("GET", "/traces/" + trace, key, null).at("/spans/0/cost").isNull()).isTrue();
    }

    @Test
    void aConfiguredPriceGivesTheCostAndAMixedTotalIsPartial() throws Exception {
        // The made-up price is 11 dollars per million tokens in and 22 out; a call takes 1000 in and 500 out.
        String key = tenant("priced", "local:made-up");
        JsonNode res = ok("POST", "/agents/echo/invoke", key, "{\"prompt\":\"hello\"}");
        assertThat(res.at("/usage/costUsd").asDouble()).isCloseTo(0.022, within(1e-9));
        assertThat(res.at("/usage/costUnknown").asBoolean(true)).isFalse();
        JsonNode r = run(key, "plain-ten");
        assertThat(r.at("/summary/totalCostUsd").asDouble()).isCloseTo(0.22, within(1e-9));
        assertThat(r.at("/summary/costUnknown").asBoolean(true)).isFalse();
        JsonNode day = ok("GET", "/usage", key, null).at("/days/0");
        assertThat(day.path("costUsd").asDouble()).isCloseTo(0.242, within(1e-9));
        assertThat(day.path("costUnknown").asBoolean(true)).isFalse();

        ok("POST", "/agents", key, """
                {"kind":"api","api":{"name":"other","version":"1","outputSchema":{"type":"string"},"route":{"fallback":["local:no-price"]}}}""");
        ok("POST", "/agents/other/invoke", key, "{\"prompt\":\"hello\"}");
        day = ok("GET", "/usage", key, null).at("/days/0");
        assertThat(day.path("costUsd").asDouble()).isCloseTo(0.242, within(1e-9));
        assertThat(day.path("costUnknown").asBoolean()).isTrue();
    }

    @Test
    void aScriptedCallIsFreeAndNotOfUnknownCost() throws Exception {
        model("test:free", i -> "good");
        String key = tenant("free", "test:free");
        assertThat(run(key, "plain-ten").at("/summary/costUnknown").asBoolean(true)).isFalse();
        assertThat(ok("GET", "/usage", key, null).at("/days/0/costUnknown").asBoolean(true)).isFalse();
    }

    @Test
    void aCostLimitThatCannotWorkIsLogged(CapturedOutput log) throws Exception {
        String key = tenant("capped", "local:no-price");
        ok("POST", "/agents", key, """
                {"kind":"agentic","agent":{"name":"capped","version":"1","route":{"fallback":["local:no-price"]},"tools":[],"maxCostUsd":0.5}}""");
        String run = ok("POST", "/agents/capped/runs", key, "{\"task\":\"hello\"}").path("runId").asString();
        for (int i = 0; i < 200 && "running".equals(ok("GET", "/agent-runs/" + run, key, null).path("status").asString()); i++) Thread.sleep(50);
        assertThat(log.getOut()).contains("capped@1").contains("cost limit of $0.5").contains("has no price");
    }
}
