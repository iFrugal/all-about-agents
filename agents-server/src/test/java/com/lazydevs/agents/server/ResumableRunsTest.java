package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import tools.jackson.databind.JsonNode;

/**
 * An eval run cut short resumes from its last finished case: finished cases are not run again, and the execution it
 * replaced can no longer write when it wakes up.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:resume;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000",
        "agents.runs.stale-after=PT3S", "agents.runs.heartbeat=PT1H"})
class ResumableRunsTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-resume");
        Files.createDirectories(ws.resolve("datasets"));
        StringBuilder cases = new StringBuilder();
        for (String id : List.of("r1", "r2", "r3", "r4")) {
            cases.append("{\"id\":\"").append(id).append("\",\"input\":{\"prompt\":\"Classify ").append(id)
                    .append("\"},\"expectations\":{\"category\":{\"category\":\"refund\"}}}\n");
        }
        Files.writeString(ws.resolve("datasets/four.jsonl"), cases);
        Files.writeString(ws.resolve("four.yaml"), """
                name: four
                dataset: datasets/four.jsonl
                concurrency: 1
                target: {type: agent, options: {agent: slowpoke}}
                scorers:
                  - {name: category, type: field_match}
                """);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "resume");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> call(String method, String path, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer test-admin-token-123456");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    JsonNode await(String id, Predicate<JsonNode> until) throws Exception {
        JsonNode r = null;
        for (int i = 0; i < 400; i++) {
            r = Json.parse(call("GET", "/api/v1/runs/" + id, null).body());
            if (until.test(r)) return r;
            Thread.sleep(100);
        }
        throw new AssertionError("gave up waiting: " + r);
    }

    @Test
    void aRunCutShortResumesFromItsLastFinishedCase() throws Exception {
        Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();
        CountDownLatch stuck = new CountDownLatch(1);
        AtomicInteger r3 = new AtomicInteger();
        catalog.register(new ScriptedModel("resume:m", req -> {
            String user = req.messages().get(req.messages().size() - 1).content();
            String id = user.replaceAll("(?s).*Classify (r\\d).*", "$1");
            calls.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
            // The first execution hangs on r3, as if the server had died there.
            if (id.equals("r3") && r3.getAndIncrement() == 0) {
                try { stuck.await(30, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            return new ModelReply("{\"category\":\"refund\"}", List.of(), new Usage(1, 1, 0.0), "m", null);
        }));
        assertThat(call("POST", "/api/v1/agents", """
                {"kind":"api","api":{"name":"slowpoke","version":"1","instructions":"Classify.",
                  "outputSchema":{"type":"object","properties":{"category":{"type":"string"}},"required":["category"]},
                  "route":{"fallback":["resume:m"]}}}""").statusCode()).isEqualTo(200);

        var started = call("POST", "/api/v1/runs", "{\"config\":\"four.yaml\"}");
        assertThat(started.statusCode()).as(started.body()).isEqualTo(202);
        String id = Json.parse(started.body()).path("id").asString();
        assertThat(Json.parse(started.body()).path("total").asInt()).isEqualTo(4);

        // Cases finish until r3 hangs, then the run stops: no heartbeat, so after a while it shows as interrupted.
        JsonNode some = await(id, r -> r.path("done").asInt() >= 1);
        if (some.path("status").asString().equals("running")
                && java.time.Instant.parse(some.path("startedAt").asString()).isAfter(java.time.Instant.now().minusSeconds(1))) {
            assertThat(call("POST", "/api/v1/runs/" + id + "/resume", null).statusCode()).as("still running").isEqualTo(409);
        }
        JsonNode cut = await(id, r -> r.path("status").asString().equals("interrupted"));
        assertThat(cut.path("resumable").asBoolean()).isTrue();
        assertThat(Json.parse(call("GET", "/api/v1/runs", null).body()).findValuesAsString("id")).contains(id);

        var resumed = call("POST", "/api/v1/runs/" + id + "/resume", null);
        assertThat(resumed.statusCode()).as(resumed.body()).isEqualTo(202);
        JsonNode done = await(id, r -> r.path("status").asString().equals("done"));
        assertThat(done.path("done").asInt()).isEqualTo(4);
        assertThat(done.path("passRate").asDouble()).isEqualTo(1.0);
        String exp = done.path("experimentId").asString();
        var results = Json.parse(call("GET", "/api/v1/experiments/" + exp + "/results", null).body());
        assertThat(results.valueStream().map(n -> n.path("caseId").asString()).toList()).containsExactlyInAnyOrder("r1", "r2", "r3", "r4");
        // Cases finished before the cut were not run again: one call per case, plus the call that hung.
        assertThat(cut.path("done").asInt()).isBetween(1, 3);
        assertThat(calls.values().stream().mapToInt(AtomicInteger::get).sum()).isEqualTo(5);
        assertThat(calls.get("r3").get()).isEqualTo(2);

        // The old execution wakes up and finishes, but cannot write: the run and its experiment stay as they are.
        stuck.countDown();
        Thread.sleep(1500);
        JsonNode after = Json.parse(call("GET", "/api/v1/runs/" + id, null).body());
        assertThat(after.path("experimentId").asString()).isEqualTo(exp);
        assertThat(after.path("status").asString()).isEqualTo("done");
        assertThat(Json.parse(call("GET", "/api/v1/experiments?name=four", null).body()).size()).isEqualTo(1);

        assertThat(call("POST", "/api/v1/runs/" + id + "/resume", null).statusCode()).as("finished").isEqualTo(409);
        assertThat(call("POST", "/api/v1/runs/er_missing/resume", null).statusCode()).isEqualTo(404);
    }

    @Test
    void aRunWhoseSuiteChangedIsNotResumed() throws Exception {
        Files.writeString(ws.resolve("datasets/one.jsonl"), "{\"id\":\"x1\",\"input\":{\"prompt\":\"Classify x1\"},\"expectations\":{}}\n");
        Files.writeString(ws.resolve("one.yaml"), """
                name: one
                dataset: datasets/one.jsonl
                target: {type: no-such-target}
                scorers:
                  - {name: category, type: field_match}
                """);
        var started = call("POST", "/api/v1/runs", "{\"config\":\"one.yaml\"}");
        String id = Json.parse(started.body()).path("id").asString();
        JsonNode failed = await(id, r -> !r.path("status").asString().equals("running"));
        assertThat(failed.path("status").asString()).isEqualTo("failed");
        assertThat(failed.path("resumable").asBoolean()).isTrue();
        Files.writeString(ws.resolve("datasets/one.jsonl"), "{\"id\":\"x2\",\"input\":{\"prompt\":\"Classify x2\"},\"expectations\":{}}\n");
        var res = call("POST", "/api/v1/runs/" + id + "/resume", null);
        assertThat(res.statusCode()).isEqualTo(409);
        assertThat(res.body()).contains("changed since this run started");
    }
}
