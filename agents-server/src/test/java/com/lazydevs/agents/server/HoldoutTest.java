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
 * Holdout cases are left out of day-to-day runs and checked by the gate on their own, so an agent that only learned
 * the everyday cases is blocked.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:holdout;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class HoldoutTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-holdout");
        Files.createDirectories(ws.resolve("datasets"));
        Files.writeString(ws.resolve("datasets/mixed.jsonl"), """
                {"id":"d1","input":{"prompt":"Classify: money back"},"expectations":{"category":{"category":"refund"}}}
                {"id":"d2","input":{"prompt":"Classify: refund please"},"expectations":{"category":{"category":"refund"}}}
                {"id":"d3","input":{"prompt":"Classify: give me a refund"},"expectations":{"category":{"category":"refund"}}}
                {"id":"h1","input":{"prompt":"Classify: where is my parcel"},"expectations":{"category":{"category":"shipping"}},"tags":["holdout"]}
                {"id":"h2","input":{"prompt":"Classify: parcel is late"},"expectations":{"category":{"category":"shipping"}},"tags":["holdout"]}
                """);
        Files.writeString(ws.resolve("mixed.yaml"), """
                name: mixed
                dataset: datasets/mixed.jsonl
                target: {type: agent, options: {agent: tuned}}
                experimentThreshold: 0.6
                scorers:
                  - {name: category, type: field_match}
                """);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "holdout");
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

    @Test
    void dayToDayRunsSkipTheHoldoutAndTheGateChecksIt() throws Exception {
        // Tuned on refunds only: always answers refund.
        catalog.register(new ScriptedModel("holdout:m", r -> new ModelReply("{\"category\":\"refund\"}", List.of(), new Usage(1, 1, 0.0), "m", null)));
        assertThat(call("POST", "/api/v1/agents", """
                {"kind":"api","api":{"name":"tuned","version":"1","instructions":"Classify.",
                  "outputSchema":{"type":"object","properties":{"category":{"type":"string"}},"required":["category"]},
                  "route":{"fallback":["holdout:m"]}}}""").statusCode()).isEqualTo(200);

        String id = Json.parse(call("POST", "/api/v1/runs", "{\"config\":\"mixed.yaml\"}").body()).path("id").asString();
        JsonNode run = null;
        for (int i = 0; i < 100; i++) {
            run = Json.parse(call("GET", "/api/v1/runs/" + id, null).body());
            if (run.path("status").asString().equals("done")) break;
            Thread.sleep(100);
        }
        assertThat(run.path("total").asInt()).isEqualTo(3);
        assertThat(run.path("passRate").asDouble()).isEqualTo(1.0);
        var daily = Json.parse(call("GET", "/api/v1/experiments/" + run.path("experimentId").asString() + "/results", null).body());
        assertThat(daily.valueStream().map(n -> n.path("caseId").asString()).toList()).containsExactly("d1", "d2", "d3");

        // Overall 3 of 5 meets the 60% threshold, but the holdout set fails on its own.
        var gate = call("POST", "/api/v1/gate", "{\"config\":\"mixed.yaml\"}");
        assertThat(gate.statusCode()).as(gate.body()).isEqualTo(409);
        JsonNode v = Json.parse(gate.body());
        assertThat(v.path("reasons").valueStream().map(JsonNode::asString).toList())
                .contains("pass rate 60.0% meets the threshold 60.0%", "holdout cases: 0.0% passed, below the threshold 60.0%");
        var all = Json.parse(call("GET", "/api/v1/experiments/" + v.path("experimentId").asString() + "/results", null).body());
        assertThat(all.valueStream().map(n -> n.path("caseId").asString()).toList()).containsExactly("d1", "d2", "d3", "h1", "h2");
    }
}
