package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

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
 * The publish gate: a version goes live only when its eval suite passes on that exact version; callers by name get
 * the live version, including over MCP; rollback returns to a version that passed; only admins can force.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:publish;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class PublishGateTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-publish");
        Files.createDirectories(ws.resolve("datasets"));
        Files.writeString(ws.resolve("datasets/sorter.jsonl"), """
                {"id":"r1","input":{"prompt":"Classify","data":{"message":"I want my money back"}},"expectations":{"category":{"category":"refund"}}}
                {"id":"r2","input":{"prompt":"Classify","data":{"message":"Where is my parcel?"}},"expectations":{"category":{"category":"shipping"}}}
                {"id":"r3","input":{"prompt":"Classify","data":{"message":"Refund please, it broke"}},"expectations":{"category":{"category":"refund"}}}
                """);
        Files.writeString(ws.resolve("sorter-gate.yaml"), """
                name: sorter-gate
                dataset: datasets/sorter.jsonl
                target: {type: agent, options: {agent: sorter}}
                experimentThreshold: 1.0
                scorers:
                  - {name: category, type: field_match, gate: true}
                """);
        Files.writeString(ws.resolve("other-agent.yaml"), """
                name: other
                dataset: datasets/sorter.jsonl
                target: {type: agent, options: {agent: someone-else}}
                scorers:
                  - {name: category, type: field_match}
                """);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "publish");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    @Autowired com.lazydevs.agents.server.release.PublishService publisher;
    final HttpClient http = HttpClient.newHttpClient();
    static final String ADMIN = "test-admin-token-123456";

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    static String sorter(String version, String model) {
        return """
                {"kind":"api","api":{"name":"sorter","version":"%s","instructions":"Classify the customer message.",
                  "outputSchema":{"type":"object","properties":{"category":{"type":"string"}},"required":["category"]},
                  "route":{"fallback":["%s"]}}}""".formatted(version, model);
    }

    static ModelReply reply(String category) {
        return new ModelReply("{\"category\":\"" + category + "\"}", List.of(), new Usage(40, 5, 0.0001), "m", null);
    }

    String category(String path) throws Exception {
        var res = call("POST", path, ADMIN, "{\"prompt\":\"Classify\",\"data\":{\"message\":\"I want my money back\"}}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        return Json.parse(res.body()).at("/output/category").asString();
    }

    @Test
    void onlyVersionsThatPassTheirSuiteGoLive() throws Exception {
        catalog.register(new ScriptedModel("pub:good", r -> {
            String user = r.messages().get(r.messages().size() - 1).content();
            return reply(user.toLowerCase().contains("refund") || user.contains("money back") ? "refund" : "shipping");
        }));
        catalog.register(new ScriptedModel("pub:bad", r -> reply("other")));
        assertThat(call("POST", "/api/v1/agents", ADMIN, sorter("1", "pub:good")).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/v1/agents", ADMIN, sorter("2", "pub:bad")).statusCode()).isEqualTo(200);

        // Before any release, callers by name get the newest saved version (the default setting).
        var none = Json.parse(call("GET", "/api/v1/agents/sorter/releases", ADMIN, null).body());
        assertThat(none.path("liveVersion").isNull()).isTrue();
        assertThat(category("/api/v1/agents/sorter/invoke")).isEqualTo("other");

        // v2 fails its suite: blocked, with reasons, and nothing goes live.
        var blocked = call("POST", "/api/v1/agents/sorter/publish", ADMIN, "{\"version\":\"2\",\"config\":\"sorter-gate.yaml\"}");
        assertThat(blocked.statusCode()).isEqualTo(409);
        JsonNode b = Json.parse(blocked.body());
        assertThat(b.path("published").asBoolean()).isFalse();
        assertThat(b.path("reasons").size()).isPositive();
        assertThat(b.path("experimentId").asString()).isNotBlank();
        assertThat(Json.parse(call("GET", "/api/v1/agents/sorter/releases", ADMIN, null).body()).path("liveVersion").isNull()).isTrue();

        // v1 passes and goes live; callers by name now get v1 although v2 is newer.
        var ok = call("POST", "/api/v1/agents/sorter/publish", ADMIN, "{\"version\":\"1\",\"config\":\"sorter-gate.yaml\"}");
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        JsonNode o = Json.parse(ok.body());
        assertThat(o.at("/release/action").asString()).isEqualTo("publish");
        String exp = o.path("experimentId").asString();
        var run = Json.parse(call("GET", "/api/v1/experiments/" + exp, ADMIN, null).body());
        assertThat(run.at("/stamp/agentVersion").asString()).isEqualTo("sorter@1");
        assertThat(category("/api/v1/agents/sorter/invoke")).isEqualTo("refund");
        assertThat(category("/api/v1/agents/sorter/invoke?version=2")).isEqualTo("other");

        // MCP clients get the live version too.
        var list = Json.parse(call("POST", "/api/v1/mcp", ADMIN, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").body());
        assertThat(list.at("/result/tools/0/description").asString()).contains("sorter@1");

        // A suite for another agent cannot publish this one; a missing version or suite is a 400.
        assertThat(call("POST", "/api/v1/agents/sorter/publish", ADMIN, "{\"version\":\"1\",\"config\":\"other-agent.yaml\"}").statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/v1/agents/sorter/publish", ADMIN, "{\"version\":\"9\",\"config\":\"sorter-gate.yaml\"}").statusCode()).isEqualTo(400);

        // Rollback only to a version that was published; v2 never was.
        assertThat(call("POST", "/api/v1/agents/sorter/rollback", ADMIN, "{\"version\":\"2\"}").statusCode()).isEqualTo(400);

        // Force needs an admin and a reason; editors cannot.
        String editor = Json.parse(call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"e\",\"role\":\"EDITOR\"}").body()).path("key").asString();
        assertThat(call("POST", "/api/v1/agents/sorter/force-publish", editor, "{\"version\":\"2\",\"note\":\"hotfix\"}").statusCode()).isEqualTo(403);
        assertThat(call("POST", "/api/v1/agents/sorter/force-publish", ADMIN, "{\"version\":\"2\"}").statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/v1/agents/sorter/force-publish", ADMIN, "{\"version\":\"2\",\"note\":\"hotfix\"}").statusCode()).isEqualTo(200);
        assertThat(category("/api/v1/agents/sorter/invoke")).isEqualTo("other");

        // Roll back to v1, which passed; an editor may.
        var back = call("POST", "/api/v1/agents/sorter/rollback", editor, "{\"version\":\"1\",\"note\":\"v2 misroutes refunds\"}");
        assertThat(back.statusCode()).as(back.body()).isEqualTo(200);
        assertThat(category("/api/v1/agents/sorter/invoke")).isEqualTo("refund");

        var rel = Json.parse(call("GET", "/api/v1/agents/sorter/releases", ADMIN, null).body());
        assertThat(rel.path("liveVersion").asString()).isEqualTo("1");
        assertThat(rel.path("history").size()).isEqualTo(3);
        assertThat(rel.at("/history/0/action").asString()).isEqualTo("rollback");
        assertThat(rel.at("/history/1/action").asString()).isEqualTo("force");
        assertThat(rel.at("/history/1/note").asString()).isEqualTo("hotfix");

        // Every step is audited.
        var audit = call("GET", "/api/v1/audit", ADMIN, null).body();
        assertThat(audit).contains("agent.publish.blocked").contains("agent.publish\"").contains("agent.publish.forced").contains("agent.rollback");

        // Viewers can see releases but not change them.
        String viewer = Json.parse(call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"v\",\"role\":\"VIEWER\"}").body()).path("key").asString();
        assertThat(call("GET", "/api/v1/agents/sorter/releases", viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/v1/agents/sorter/rollback", viewer, "{\"version\":\"1\"}").statusCode()).isEqualTo(403);
    }

    @Test
    void aPublishThatIsCutOffLeavesATraceAndPublishesNothing() throws Exception {
        var asked = new java.util.concurrent.CountDownLatch(3);
        var release = new java.util.concurrent.CountDownLatch(1);
        catalog.register(new ScriptedModel("pub:slow", r -> {
            String user = r.messages().get(r.messages().size() - 1).content().toLowerCase();
            asked.countDown();
            // Two cases are answered, and right. The third is cut off.
            if (user.contains("parcel")) {
                try {
                    release.await(30, java.util.concurrent.TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            return reply(user.contains("parcel") ? "shipping" : "refund");
        }));
        TestApi api = TestApi.tenant(port, "cut");
        api.ok("POST", "/agents", sorter("1", "pub:slow").replace("sorter", "cutter"));
        Files.writeString(ws.resolve("cutter-gate.yaml"), Files.readString(ws.resolve("sorter-gate.yaml")).replace("agent: sorter", "agent: cutter"));
        var error = new java.util.concurrent.atomic.AtomicReference<Throwable>();
        Thread publish = Thread.ofVirtual().start(() -> {
            try {
                publisher.publish("cut", "alice", "cutter", "1", "cutter-gate.yaml", null);
            } catch (Exception e) {
                error.set(e);
            }
        });
        assertThat(asked.await(30, java.util.concurrent.TimeUnit.SECONDS)).isTrue();

        // This is all that is left when the server dies here: who started it, for which version, and nothing published.
        JsonNode started = audited(api, "agent.publish.start");
        assertThat(started.path("actor").asString()).isEqualTo("alice");
        assertThat(started.toString()).contains("cutter-gate.yaml");
        assertThat(api.get("/agents/cutter/releases").path("history").isEmpty()).isTrue();

        // A publish that is interrupted says so itself.
        publish.interrupt();
        Thread.sleep(200);
        release.countDown();
        publish.join();
        assertThat(error.get()).isNotNull();
        assertThat(audited(api, "agent.publish.failed").toString()).contains("interrupted");
        assertThat(api.get("/agents/cutter/releases").path("history").isEmpty()).isTrue();
    }

    /** The newest audit entry of this kind. */
    JsonNode audited(TestApi api, String action) throws Exception {
        for (JsonNode a : api.get("/audit").path("entries")) {
            if (action.equals(a.path("action").asString())) return a;
        }
        throw new AssertionError("no audit entry " + action);
    }
}
