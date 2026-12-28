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
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import tools.jackson.databind.JsonNode;

/** People comment on eval results and override outcomes with a reason; the scored run never changes. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:notes;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class ResultNotesTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-notes");
        Files.createDirectories(ws.resolve("datasets"));
        Files.writeString(ws.resolve("datasets/sorter.jsonl"), """
                {"id":"r1","input":{"prompt":"Classify","data":{"message":"I want my money back"}},"expectations":{"category":{"category":"refund"}}}
                {"id":"r2","input":{"prompt":"Classify","data":{"message":"Where is my parcel?"}},"expectations":{"category":{"category":"shipping"}}}
                """);
        Files.writeString(ws.resolve("sorter.yaml"), """
                name: sorter-notes
                dataset: datasets/sorter.jsonl
                target: {type: agent, options: {agent: sorter}}
                scorers:
                  - {name: category, type: field_match, gate: true}
                """);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "notes");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    final HttpClient http = HttpClient.newHttpClient();
    static final String ADMIN = "test-admin-token-123456";

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void notesAndOverridesSitBesideTheScoredRun() throws Exception {
        // Everything is a refund: r1 passes, r2 fails.
        catalog.register(new ScriptedModel("notes:m", r -> new ModelReply("{\"category\":\"refund\"}", List.of(), new Usage(1, 1, 0.0), "m", null)));
        assertThat(call("POST", "/api/v1/agents", ADMIN, """
                {"kind":"api","api":{"name":"sorter","version":"1","instructions":"Classify.",
                  "outputSchema":{"type":"object","properties":{"category":{"type":"string"}},"required":["category"]},
                  "route":{"fallback":["notes:m"]}}}""").statusCode()).isEqualTo(200);
        var gate = Json.parse(call("POST", "/api/v1/agents/sorter/publish", ADMIN, "{\"version\":\"1\",\"config\":\"sorter.yaml\"}").body());
        String exp = gate.path("experimentId").asString();
        assertThat(exp).isNotBlank();
        String path = "/api/v1/experiments/" + exp + "/notes";

        var empty = Json.parse(call("GET", path, ADMIN, null).body());
        assertThat(empty.path("notes")).isEmpty();
        assertThat(empty.path("passRateWithOverrides").isNull()).isTrue();

        var comment = call("POST", path, ADMIN, "{\"caseId\":\"r1\",\"comment\":\"Fine, but terse.\"}");
        assertThat(comment.statusCode()).as(comment.body()).isEqualTo(200);
        assertThat(Json.parse(comment.body()).path("overrides").asInt()).isZero();

        var over = call("POST", path, ADMIN, "{\"caseId\":\"r2\",\"trial\":1,\"outcome\":\"pass\",\"comment\":\"The reference answer is wrong: the parcel note mentions a refund.\"}");
        assertThat(over.statusCode()).as(over.body()).isEqualTo(200);
        JsonNode v = Json.parse(over.body());
        assertThat(v.path("overrides").asInt()).isEqualTo(1);
        assertThat(v.path("passRateWithOverrides").asDouble()).isEqualTo(1.0);
        assertThat(v.path("notes")).hasSize(2);
        assertThat(v.at("/notes/1/actor").asString()).isNotBlank();
        assertThat(v.at("/notes/1/outcome").asString()).isEqualTo("pass");

        // The newest override wins.
        call("POST", path, ADMIN, "{\"caseId\":\"r2\",\"outcome\":\"fail\",\"comment\":\"Checked again, the label was right to fail.\"}");
        assertThat(Json.parse(call("GET", path, ADMIN, null).body()).path("passRateWithOverrides").asDouble()).isEqualTo(0.5);

        // The scored run itself is unchanged.
        var run = Json.parse(call("GET", "/api/v1/experiments/" + exp, ADMIN, null).body());
        assertThat(run.at("/summary/passRate").asDouble()).isEqualTo(0.5);

        record Bad(String body, int status, String error) {}
        for (var b : List.of(
                new Bad("{\"caseId\":\"r2\",\"outcome\":\"pass\"}", 400, "say why"),
                new Bad("{\"caseId\":\"r2\",\"outcome\":\"maybe\",\"comment\":\"x\"}", 400, "pass or fail"),
                new Bad("{\"caseId\":\"r2\"}", 400, "add a comment"),
                new Bad("{\"caseId\":\"nope\",\"comment\":\"x\"}", 400, "has no case"),
                new Bad("{\"caseId\":\"r2\",\"trial\":3,\"comment\":\"x\"}", 400, "has no case"),
                new Bad("{\"caseId\":\"r2\",\"comment\":\"" + "x".repeat(4001) + "\"}", 400, "at most"))) {
            var res = call("POST", path, ADMIN, b.body());
            assertThat(res.statusCode()).as(b.body()).isEqualTo(b.status());
            assertThat(res.body()).contains(b.error());
        }
        assertThat(call("POST", "/api/v1/experiments/exp_missing/notes", ADMIN, "{\"caseId\":\"r1\",\"comment\":\"x\"}").statusCode()).isEqualTo(404);

        // Viewers read notes but cannot add them; every override is in the audit log.
        String viewer = Json.parse(call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"v\",\"role\":\"VIEWER\"}").body()).path("key").asString();
        assertThat(call("GET", path, viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("POST", path, viewer, "{\"caseId\":\"r1\",\"comment\":\"x\"}").statusCode()).isEqualTo(403);
        assertThat(call("GET", "/api/v1/audit?limit=50", ADMIN, null).body()).contains("result.override");
    }

    /** A comparison or gate answer without what differs between any two runs. */
    static String verdict(HttpResponse<String> r) {
        assertThat(r.statusCode()).as(r.body()).isIn(200, 409);
        var o = (tools.jackson.databind.node.ObjectNode) Json.parse(r.body());
        o.remove("experimentId");
        return o.toString();
    }

    @Test
    void anErroredCaseCanBeOverriddenAndEveryVerdictKeepsUsingTheScoredResult() throws Exception {
        // The provider refuses r2, so that case has no verdict of its own.
        catalog.register(new ScriptedModel("notes:half", r -> {
            if (r.messages().toString().contains("parcel")) throw new ModelException(ModelException.Kind.CONTENT_FILTERED, "simulated filter");
            return new ModelReply("{\"category\":\"refund\"}", List.of(), new Usage(1, 1, 0.0), "m", null);
        }));
        assertThat(call("POST", "/api/v1/agents", ADMIN, """
                {"kind":"api","api":{"name":"halfsorter","version":"1","instructions":"Classify.","route":{"fallback":["notes:half"]},
                  "outputSchema":{"type":"object","properties":{"category":{"type":"string"}},"required":["category"]}}}""").statusCode()).isEqualTo(200);
        Files.writeString(ws.resolve("half.yaml"), Files.readString(ws.resolve("sorter.yaml")).replace("agent: sorter", "agent: halfsorter").replace("sorter-notes", "half-notes"));
        String gate = "{\"config\":\"half.yaml\",\"baseline\":\"half\"}";
        String exp = Json.parse(call("POST", "/api/v1/gate", ADMIN, "{\"config\":\"half.yaml\"}").body()).path("experimentId").asString();
        assertThat(call("PUT", "/api/v1/baselines/half", ADMIN, "{\"experimentId\":\"" + exp + "\"}").statusCode()).isLessThan(300);
        String compare = "/api/v1/compare?baseline=half&current=" + exp;
        String run = "/api/v1/experiments/" + exp;
        var summary = Json.parse(call("GET", run, ADMIN, null).body()).path("summary");
        assertThat(summary.path("errors").asInt()).isEqualTo(1);
        String compared = verdict(call("GET", compare, ADMIN, null)), gated = verdict(call("POST", "/api/v1/gate", ADMIN, gate));
        assertThat(compared).contains("\"baselineErrors\":1");

        for (var o : List.of(java.util.Map.entry("fail", 0.5), java.util.Map.entry("pass", 1.0))) {
            var over = call("POST", run + "/notes", ADMIN, "{\"caseId\":\"r2\",\"outcome\":\"" + o.getKey() + "\",\"comment\":\"Checked by hand.\"}");
            assertThat(over.statusCode()).as(over.body()).isEqualTo(200);
            assertThat(Json.parse(over.body()).path("overrides").asInt()).isEqualTo(1);
            assertThat(Json.parse(over.body()).path("passRateWithOverrides").asDouble()).isEqualTo(o.getValue());

            // A new run has no overrides, so a baseline with some would show a drop that is none. All three use the scored result.
            assertThat(Json.parse(call("GET", run, ADMIN, null).body()).path("summary")).isEqualTo(summary);
            assertThat(call("GET", run + "/results", ADMIN, null).body()).contains("\"outcome\":\"error\"");
            assertThat(verdict(call("GET", compare, ADMIN, null))).isEqualTo(compared);
            assertThat(verdict(call("POST", "/api/v1/gate", ADMIN, gate))).isEqualTo(gated);
        }
    }
}
