package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import com.lazydevs.agents.eval.judge.JudgeResponse;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import tools.jackson.databind.JsonNode;

/**
 * Live-traffic sampling: a monitor scores a share of an agent's production calls after the caller has its answer,
 * with scorers that need no expected answer, and never with the command scorer.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:online;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.llm.limits.max-wait=PT0.2S",
        "agents.llm.limits.eval-max-wait=PT7S",
        "agents.canary.tick-ms=3600000"})
class OnlineEvalsTest {

    static final List<JudgeRequest> judged = new CopyOnWriteArrayList<>();
    static final List<String> judgedAs = new CopyOnWriteArrayList<>();
    static final CountDownLatch slow = new CountDownLatch(1);
    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-online");
        Files.createDirectories(ws.resolve("datasets"));
    }

    @TestConfiguration
    static class RecordingJudge {
        /** Passes an answer that labels a refund as a refund; fails anything else. */
        @Bean @Primary JudgeGateway recordingJudge() {
            return req -> {
                judged.add(req);
                judgedAs.add(LlmCallContext.tenant() + " " + RateLimitWait.current().max(null));
                if (req.prompt().contains("judge is down")) throw new IllegalStateException("rate limited by p:judge-m after waiting 7 s");
                if (req.prompt().contains("judge is slow")) {
                    try {
                        slow.await(30, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        throw new IllegalStateException(e);
                    }
                }
                boolean fits = req.prompt().contains("refund please");
                return new JudgeResponse(Json.write(Json.object().put("reasoning", "checked").put("score", fits ? 1.0 : 0.0)), "judge-m", false);
            };
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "online");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    final HttpClient http = HttpClient.newHttpClient();
    static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"label\":{\"type\":\"string\"}},\"required\":[\"label\"]}";

    HttpResponse<String> call(String method, String path, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer test-admin-token-123456");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    JsonNode report(String agent, int atLeast) throws Exception {
        JsonNode r = null;
        for (int i = 0; i < 100; i++) {
            r = Json.parse(call("GET", "/api/v1/agents/" + agent + "/monitor", null).body());
            if (r.path("recent").size() >= atLeast) return r;
            Thread.sleep(100);
        }
        return r;
    }

    @Test
    void scoresASampleOfLiveCalls() throws Exception {
        // The model labels everything a refund: right for the first prompt, wrong for the second.
        catalog.register(ScriptedModel.of("on:m", r -> "{\"label\":\"refund\"}"));
        var saved = call("POST", "/api/v1/agents", """
                {"kind":"api","api":{"name":"triage","version":"1","outputSchema":%s,"route":{"fallback":["on:m"]}}}""".formatted(SCHEMA));
        assertThat(saved.statusCode()).as(saved.body()).isEqualTo(200);

        // No monitor yet: calls are not scored.
        assertThat(call("POST", "/api/v1/agents/triage/invoke", "{\"prompt\":\"before\"}").statusCode()).isEqualTo(200);
        var none = Json.parse(call("GET", "/api/v1/agents/triage/monitor", null).body());
        assertThat(none.path("monitor").isNull()).isTrue();
        assertThat(none.at("/summary/scored").asInt()).isZero();

        var put = call("PUT", "/api/v1/agents/triage/monitor", """
                {"rate":1.0,"passThreshold":0.75,"judge":{"provider":"p","model":"judge-m"},
                 "scorers":[{"name":"shape","type":"json_schema","gate":true,"config":{"schema":%s}},
                            {"name":"fit","type":"llm_judge","config":{"rubric":"Is the label right for the message?"}}]}""".formatted(SCHEMA));
        assertThat(put.statusCode()).as(put.body()).isEqualTo(200);
        assertThat(Json.parse(put.body()).path("enabled").asBoolean()).isTrue();

        var right = call("POST", "/api/v1/agents/triage/invoke", "{\"prompt\":\"refund please\"}");
        var wrong = call("POST", "/api/v1/agents/triage/invoke", "{\"prompt\":\"where is my parcel\",\"data\":{\"order\":7}}");
        assertThat(right.statusCode()).isEqualTo(200);
        assertThat(wrong.statusCode()).isEqualTo(200);

        JsonNode r = report("triage", 2);
        assertThat(r.path("recent")).hasSize(2);
        assertThat(r.at("/summary/scored").asInt()).isEqualTo(2);
        assertThat(r.at("/summary/passRate").asDouble()).isEqualTo(0.5);
        assertThat(r.at("/summary/meanByScorer/shape").asDouble()).isEqualTo(1.0);
        assertThat(r.at("/summary/meanByScorer/fit").asDouble()).isEqualTo(0.5);
        for (JsonNode s : r.path("recent")) {
            assertThat(s.path("version").asString()).isEqualTo("1");
            assertThat(call("GET", "/api/v1/traces/" + s.path("traceId").asString(), null).statusCode()).isEqualTo(200);
        }
        // The judge saw what the caller sent, including the data.
        assertThat(judged).anySatisfy(j -> assertThat(j.prompt()).contains("where is my parcel").contains("order"));
        assertThat(judged).allSatisfy(j -> assertThat(j.judge().model()).isEqualTo("judge-m"));

        // Off: calls are no longer scored.
        assertThat(call("PUT", "/api/v1/agents/triage/monitor", """
                {"rate":1.0,"enabled":false,"scorers":[{"type":"json_schema","config":{"schema":%s}}]}""".formatted(SCHEMA)).statusCode()).isEqualTo(200);
        call("POST", "/api/v1/agents/triage/invoke", "{\"prompt\":\"refund please\"}");
        // Rate 0: nothing is sampled.
        assertThat(call("PUT", "/api/v1/agents/triage/monitor", """
                {"rate":0,"scorers":[{"type":"json_schema","config":{"schema":%s}}]}""".formatted(SCHEMA)).statusCode()).isEqualTo(200);
        call("POST", "/api/v1/agents/triage/invoke", "{\"prompt\":\"refund please\"}");
        Thread.sleep(500);
        assertThat(report("triage", 3).path("recent")).hasSize(2);
    }

    /** A tenant with an agent "triage" whose every call is scored by the judge and the schema check. */
    TestApi monitored(String tenant) throws Exception {
        catalog.register(new ScriptedModel("on:" + tenant, r -> {
            String prompt = r.messages().getLast().content();
            if (prompt.contains("busy")) throw new ModelException(ModelException.Kind.RATE_LIMITED, "HTTP 429");
            if (prompt.contains("outage")) throw new ModelException(ModelException.Kind.UNAVAILABLE, "HTTP 500");
            return ModelReply.text("{\"label\":\"refund\"}");
        }));
        var api = TestApi.tenant(port, tenant);
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"triage","version":"1","outputSchema":%s,"route":{"fallback":["on:%s"]}}}""".formatted(SCHEMA, tenant));
        api.ok("PUT", "/agents/triage/monitor", """
                {"rate":1.0,"judge":{"provider":"p","model":"judge-m"},"scorers":[{"name":"shape","type":"json_schema","config":{"schema":%s}},
                  {"name":"fit","type":"llm_judge","config":{"rubric":"Is the label right for the message?"}}]}""".formatted(SCHEMA));
        return api;
    }

    static JsonNode report(TestApi api, int atLeast) throws Exception {
        JsonNode r = null;
        for (int i = 0; i < 100; i++) {
            r = api.get("/agents/triage/monitor");
            if (r.path("recent").size() >= atLeast) return r;
            Thread.sleep(100);
        }
        return r;
    }

    @Test
    void callsThatCouldNotBeScoredAreErrorsAndNotBadAnswers() throws Exception {
        var api = monitored("online-errors");
        assertThat(api.call("POST", "/agents/triage/invoke", "{\"prompt\":\"outage\"}").statusCode()).isEqualTo(503);
        JsonNode r = report(api, 1);
        assertThat(r.at("/summary/scored").asInt()).as(r.toString()).isZero();
        assertThat(r.at("/summary/errors").asInt()).isEqualTo(1);
        assertThat(r.at("/summary/passRate").isNull()).isTrue();
        assertThat(r.at("/summary/meanScore").isNull()).isTrue();

        api.ok("POST", "/agents/triage/invoke", "{\"prompt\":\"the judge is down\"}");
        api.ok("POST", "/agents/triage/invoke", "{\"prompt\":\"refund please\"}");
        // Last, because the model then pauses for every caller.
        assertThat(api.call("POST", "/agents/triage/invoke", "{\"prompt\":\"busy\"}").statusCode()).isEqualTo(429);
        r = report(api, 4);
        assertThat(r.at("/summary/scored").asInt()).as(r.toString()).isEqualTo(1);
        assertThat(r.at("/summary/errors").asInt()).isEqualTo(3);
        assertThat(r.at("/summary/passRate").asDouble()).isEqualTo(1.0);
        assertThat(r.at("/summary/meanScore").asDouble()).isEqualTo(1.0);
        assertThat(r.at("/summary/meanByScorer/fit").asDouble()).isEqualTo(1.0);
        assertThat(r.at("/summary/errorsByScorer/fit").asInt()).isEqualTo(1);
        assertThat(r.path("recent")).filteredOn(s -> "error".equals(s.path("outcome").asString())).hasSize(3)
                .allSatisfy(s -> assertThat(s.path("score").isNull()).isTrue());
        assertThat(r.path("recent").valueStream().map(s -> s.path("error").asString("")).toList())
                .anyMatch(e -> e.contains("rate limited by on:online-errors")).anyMatch(e -> e.contains("HTTP 500"))
                .anyMatch(e -> e.startsWith("fit: ") && e.contains("rate limited by p:judge-m"));
    }

    @Test
    void callsThatEvalsMakeAreNotLiveTraffic() throws Exception {
        var api = monitored("online-evals");
        Files.writeString(ws.resolve("datasets/two.jsonl"), "{\"id\":\"a\",\"input\":\"refund please\"}\n{\"id\":\"b\",\"input\":\"refund please, now\"}\n");
        Files.writeString(ws.resolve("two.yaml"), """
                name: two
                dataset: datasets/two.jsonl
                target: {type: agent, options: {agent: triage}}
                scorers: [{name: shape, type: json_schema, config: {schema: {type: object}}}]
                """);
        assertThat(api.eval("two.yaml").at("/summary/passed").asInt()).isEqualTo(2);
        api.ok("POST", "/agents/triage/invoke", "{\"prompt\":\"refund please\"}");
        report(api, 1);
        Thread.sleep(500);
        assertThat(report(api, 1).path("recent")).hasSize(1);
        assertThat(api.get("/traces?limit=10")).hasSize(3);
    }

    @Test
    void theJudgeRunsForTheTenantWithTheEvalWaitAndNeverHoldsUpTheCaller() throws Exception {
        var api = monitored("online-slow");
        long start = System.nanoTime();
        assertThat(api.ok("POST", "/agents/triage/invoke", "{\"prompt\":\"the judge is slow\"}").path("valid").asBoolean()).isTrue();
        assertThat((System.nanoTime() - start) / 1_000_000).isLessThan(10_000);
        for (int i = 0; i < 100 && judgedAs.stream().noneMatch(j -> j.startsWith("online-slow ")); i++) Thread.sleep(50);
        assertThat(judgedAs).contains("online-slow PT7S");
        assertThat(api.get("/agents/triage/monitor").path("recent")).as("still being judged").isEmpty();
        slow.countDown();
        assertThat(report(api, 1).path("recent")).hasSize(1);
    }

    @Test
    void refusesScorersThatCannotRunOnLiveTraffic() throws Exception {
        catalog.register(ScriptedModel.of("on:x", r -> "{\"label\":\"x\"}"));
        call("POST", "/api/v1/agents", """
                {"kind":"api","api":{"name":"guarded","version":"1","route":{"fallback":["on:x"]}}}""");
        record Case(String body, String error) {}
        for (var c : List.of(
                new Case("{\"rate\":1,\"scorers\":[{\"type\":\"command\",\"config\":{\"command\":[\"sh\",\"-c\",\"id\"]}}]}", "cannot run on live traffic"),
                new Case("{\"rate\":1,\"scorers\":[{\"type\":\"exact\"}]}", "needs an expected answer"),
                new Case("{\"rate\":1,\"scorers\":[{\"type\":\"llm_judge\",\"config\":{\"rubric\":\"r\"}}]}", "needs a judge model"),
                new Case("{\"rate\":1,\"scorers\":[{\"type\":\"llm_judge\"}]}", "needs a rubric"),
                new Case("{\"rate\":2,\"scorers\":[{\"type\":\"budget\"}]}", "rate must be between 0 and 1"),
                new Case("{\"rate\":1,\"scorers\":[]}", "at least one scorer"),
                new Case("{\"rate\":1,\"scorers\":[{\"type\":\"budget\"},{\"type\":\"budget\"}]}", "two scorers are named"))) {
            var res = call("PUT", "/api/v1/agents/guarded/monitor", c.body());
            assertThat(res.statusCode()).as(c.body()).isEqualTo(400);
            assertThat(res.body()).as(c.body()).contains(c.error());
        }
        assertThat(call("PUT", "/api/v1/agents/nobody/monitor", "{\"rate\":1,\"scorers\":[{\"type\":\"budget\"}]}").statusCode()).isEqualTo(404);
    }
}
