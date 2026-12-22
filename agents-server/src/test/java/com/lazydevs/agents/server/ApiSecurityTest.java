package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.demo.DemoKit;
import tools.jackson.databind.JsonNode;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:api;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class ApiSecurityTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-ws");
        DemoKit.write(ws);
        Files.writeString(ws.resolve("imported.yaml"), """
                name: imported
                dataset: datasets/imported.jsonl
                target: {type: traces, options: {source: otel}}
                scorers:
                  - {name: trajectory, type: tool_calls}
                  - {name: end_state, type: end_state}
                """);
        Files.writeString(ws.resolve("datasets/imported.jsonl"),
                "{\"id\":\"case-7\",\"input\":\"cancel #W1\",\"expectations\":{\"trajectory\":{\"calls\":[{\"name\":\"cancel_pending_order\"}]},\"end_state\":{\"orders\":{\"#W1\":{\"status\":\"cancelled\"}}}}}\n");
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "api");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    String key(String tenant, String role) throws Exception {
        var r = call("POST", "/api/v1/keys", "test-admin-token-123456", "{\"tenant\":\"" + tenant + "\",\"name\":\"" + role + "\",\"role\":\"" + role + "\"}");
        assertThat(r.statusCode()).isEqualTo(200);
        return Json.parse(r.body()).path("key").asString();
    }

    @Test
    void endToEndWithRolesTenantsAndTraversalProtection() throws Exception {
        assertThat(call("GET", "/api/v1/experiments", null, null).statusCode()).isEqualTo(401);
        assertThat(call("GET", "/api/v1/experiments", "wrong", null).statusCode()).isEqualTo(401);

        String viewer = key("acme", "VIEWER");
        String editor = key("acme", "EDITOR");
        String otherTenant = key("globex", "EDITOR");

        assertThat(call("POST", "/api/v1/gate", viewer, "{\"config\":\"security.yaml\"}").statusCode()).isEqualTo(403);
        assertThat(call("POST", "/api/v1/gate", editor, "{\"config\":\"../../etc/passwd\"}").statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/v1/gate", editor, "{\"config\":\"/etc/passwd\"}").statusCode()).isEqualTo(400);

        var gate = call("POST", "/api/v1/gate", editor, "{\"config\":\"security.yaml\"}");
        assertThat(gate.statusCode()).isIn(200, 409);
        String expId = Json.parse(gate.body()).path("experimentId").asString();

        assertThat(call("GET", "/api/v1/experiments/" + expId, viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("GET", "/api/v1/experiments/" + expId, otherTenant, null).statusCode()).isEqualTo(404);
        var report = call("GET", "/api/v1/experiments/" + expId + "/report", viewer, null);
        assertThat(report.headers().firstValue("Content-Security-Policy").orElse("")).contains("default-src 'none'");

        String otlp = new String(getClass().getResourceAsStream("/otlp-sample.json").readAllBytes());
        var ing = call("POST", "/api/v1/traces", editor, otlp);
        assertThat(ing.statusCode()).isEqualTo(200);
        assertThat(Json.parse(ing.body()).path("stored").asInt()).isEqualTo(1);

        var audit = call("GET", "/api/v1/audit", "test-admin-token-123456", null);
        assertThat(Json.parse(audit.body()).path("intact").asBoolean()).isTrue();
        var acmeAudit = Json.parse(call("GET", "/api/v1/keys", "test-admin-token-123456", null).body());
        assertThat(acmeAudit.isArray()).isTrue();
    }

    @Test
    void importedTracesAreScoredWithoutCallingTheAgent() throws Exception {
        String admin = "test-admin-token-123456";
        String otlp = new String(getClass().getResourceAsStream("/otlp-sample.json").readAllBytes());
        assertThat(call("POST", "/api/v1/traces", admin, otlp).statusCode()).isEqualTo(200);
        var run = call("POST", "/api/v1/runs", admin, "{\"config\":\"imported.yaml\"}");
        assertThat(run.statusCode()).isEqualTo(202);
        String job = Json.parse(run.body()).path("id").asString();
        JsonNode status = null;
        for (int i = 0; i < 50; i++) {
            status = Json.parse(call("GET", "/api/v1/runs/" + job, admin, null).body());
            if (!"running".equals(status.path("status").asString())) break;
            Thread.sleep(100);
        }
        assertThat(status.path("status").asString()).isEqualTo("done");
        assertThat(status.path("passRate").asDouble()).isEqualTo(1.0);
    }
}
