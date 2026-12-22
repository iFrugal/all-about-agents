package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

import com.lazydevs.agents.eval.dataset.DatasetLoader;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeResponse;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.json.Json;
import tools.jackson.databind.JsonNode;

/** A model suggests dataset cases; nothing enters the dataset until a person approves it. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:suggest;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class CaseSuggestionsTest {

    static final AtomicReference<String> seen = new AtomicReference<>();
    static final String GOOD = """
            Here you go: {"cases":[
              {"id":"r1","input":{"prompt":"Classify","data":{"message":"Package arrived crushed"}},"expectations":{"category":{"category":"damage"}},"tags":["needs-review"]},
              {"id":"s2","input":{"prompt":"Classify","data":{"message":"Cancel my order, key sk-live-ABCDEFGHIJKLMNOPQRSTUVWX12345"}},"expectations":{"category":{"category":"cancel"}}},
              {"id":"s3","input":"no expectations"},
              {"id":"s4","input":"sneaky","expectations":{"contains":"x"},"tags":["holdout"]}
            ]}""";

    /** Provider "gen" is a scripted generator (model "m" answers with cases, "bad" refuses); the rest is the offline judge. */
    @TestConfiguration
    static class ScriptedGenerator {
        @Bean @Primary JudgeGateway scriptedGenerator() {
            var offline = new OfflineJudge();
            return req -> {
                if (!"gen".equals(req.judge().provider())) return offline.complete(req);
                seen.set(req.system() + "\n" + req.prompt());
                return new JudgeResponse("m".equals(req.judge().model()) ? GOOD : "I cannot help with that.", "gen", false);
            };
        }
    }

    static Path ws;
    static final String ORIGINAL = """
            {"id":"r1","input":{"prompt":"Classify","data":{"message":"I want my money back"}},"expectations":{"category":{"category":"refund"}}}
            {"id":"h1","input":{"prompt":"Classify","data":{"message":"secret holdout text"}},"expectations":{"category":{"category":"other"}},"tags":["holdout"]}
            """;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-suggest");
        Files.createDirectories(ws.resolve("datasets"));
        Files.writeString(ws.resolve("datasets/sorter.jsonl"), ORIGINAL);
        Files.writeString(ws.resolve("datasets/offline.jsonl"), ORIGINAL);
        Files.writeString(ws.resolve("datasets/sorter.csv"), "id,input\nx,hello\n");
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "suggest");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();
    static final String ADMIN = "test-admin-token-123456";

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void suggestedCasesWaitForAPerson() throws Exception {
        String gen = "\"generator\":{\"provider\":\"gen\",\"model\":\"m\"}";
        var made = call("POST", "/api/v1/dataset-suggestions", ADMIN,
                "{\"dataset\":\"datasets/sorter.jsonl\",\"count\":4,\"guidance\":\"Shipping edge cases\"," + gen + "}");
        assertThat(made.statusCode()).as(made.body()).isEqualTo(200);
        JsonNode v = Json.parse(made.body());
        assertThat(v.path("suggestions")).hasSize(2);
        assertThat(v.path("dropped")).hasSize(2);
        assertThat(v.path("dropped").toString()).contains("expectation").contains("holdout");
        // Holdout cases are never shown to the generator; guidance is.
        assertThat(seen.get()).contains("money back").contains("Shipping edge cases").doesNotContain("secret holdout");
        JsonNode first = v.path("suggestions").get(0);
        assertThat(first.path("status").asString()).isEqualTo("pending");
        // A clashing id is replaced; tags say synthetic, not needs-review; secrets are redacted.
        assertThat(first.at("/proposedCase/id").asString()).startsWith("syn-");
        assertThat(first.at("/proposedCase/tags").toString()).contains("synthetic").doesNotContain("needs-review");
        assertThat(v.path("suggestions").get(1).toString()).doesNotContain("ABCDEFGHIJKLMNOP");
        // Nothing enters the dataset yet.
        assertThat(Files.readString(ws.resolve("datasets/sorter.jsonl"))).isEqualTo(ORIGINAL);

        String a = first.path("id").asString(), b = v.path("suggestions").get(1).path("id").asString();
        var edited = Json.object();
        edited.put("id", "damage-1");
        edited.set("input", first.at("/proposedCase/input"));
        edited.set("expectations", first.at("/proposedCase/expectations"));
        var approved = call("POST", "/api/v1/dataset-suggestions/" + a + "/approve", ADMIN,
                "{\"proposedCase\":" + Json.write(edited) + "}");
        assertThat(approved.statusCode()).as(approved.body()).isEqualTo(200);
        assertThat(Json.parse(approved.body()).path("status").asString()).isEqualTo("approved");
        var d = new DatasetLoader().load(ws.resolve("datasets/sorter.jsonl"));
        assertThat(d.cases()).extracting(c -> c.id()).containsExactly("r1", "h1", "damage-1");
        assertThat(d.cases().get(2).tags()).containsExactly("synthetic");

        // Decided once only; a rejection keeps the dataset as it is.
        assertThat(call("POST", "/api/v1/dataset-suggestions/" + a + "/approve", ADMIN, null).statusCode()).isEqualTo(409);
        assertThat(call("POST", "/api/v1/dataset-suggestions/" + b + "/reject", ADMIN, "{\"note\":\"Not a real customer phrase.\"}").statusCode()).isEqualTo(200);
        assertThat(new DatasetLoader().load(ws.resolve("datasets/sorter.jsonl")).cases()).hasSize(3);
        var list = Json.parse(call("GET", "/api/v1/dataset-suggestions?dataset=datasets/sorter.jsonl", ADMIN, null).body());
        assertThat(list).hasSize(2);
        assertThat(Json.parse(call("GET", "/api/v1/dataset-suggestions?dataset=datasets/sorter.jsonl&status=pending", ADMIN, null).body())).isEmpty();

        record Bad(String body, int status, String error) {}
        for (var x : List.of(
                new Bad("{\"dataset\":\"datasets/sorter.csv\"," + gen + "}", 400, "JSONL"),
                new Bad("{\"dataset\":\"../etc/x.jsonl\"," + gen + "}", 400, "workspace"),
                new Bad("{\"dataset\":\"datasets/sorter.jsonl\",\"count\":50," + gen + "}", 400, "count"),
                new Bad("{\"dataset\":\"datasets/sorter.jsonl\"}", 400, "generator"))) {
            var res = call("POST", "/api/v1/dataset-suggestions", ADMIN, x.body());
            assertThat(res.statusCode()).as(x.body()).isEqualTo(x.status());
            assertThat(res.body()).contains(x.error());
        }
        assertThat(call("POST", "/api/v1/dataset-suggestions", ADMIN,
                "{\"dataset\":\"datasets/sorter.jsonl\",\"generator\":{\"provider\":\"gen\",\"model\":\"bad\"}}").statusCode()).isEqualTo(502);
        assertThat(call("POST", "/api/v1/dataset-suggestions/prop_missing/approve", ADMIN, null).statusCode()).isEqualTo(404);

        String viewer = Json.parse(call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"v\",\"role\":\"VIEWER\"}").body()).path("key").asString();
        assertThat(call("GET", "/api/v1/dataset-suggestions", viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/v1/dataset-suggestions", viewer, "{\"dataset\":\"datasets/sorter.jsonl\"," + gen + "}").statusCode()).isEqualTo(403);
        String audit = call("GET", "/api/v1/audit?limit=50", ADMIN, null).body();
        assertThat(audit).contains("dataset.suggest").contains("dataset.case.approve").contains("dataset.case.reject");
    }

    @Test
    void offlineGeneratorMakesMarkedVariants() throws Exception {
        var made = call("POST", "/api/v1/dataset-suggestions", ADMIN,
                "{\"dataset\":\"datasets/offline.jsonl\",\"count\":2,\"generator\":{\"provider\":\"offline\",\"model\":\"heuristic\"}}");
        assertThat(made.statusCode()).as(made.body()).isEqualTo(200);
        assertThat(Json.parse(made.body()).path("suggestions")).hasSize(2);
        assertThat(made.body()).contains("variant").doesNotContain("secret holdout");
    }
}
