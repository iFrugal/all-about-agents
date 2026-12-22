package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.json.SchemaValidator;
import com.lazydevs.agents.demo.DemoKit;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Keeps docs/openapi/v1.json honest. The file must match what the server describes, and real responses must match
 * the file. After a deliberate API change, regenerate it with -Dopenapi.update=true and commit the diff.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:openapi;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.api.cors-origins=https://ui.example.com",
        "agents.canary.tick-ms=3600000"})
class OpenApiContractTest {

    static final Path SPEC = Path.of("../docs/openapi/v1.json");
    static final String ADMIN = "test-admin-token-123456";
    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-openapi");
        DemoKit.write(ws);
        Files.createDirectories(ws.resolve("kb"));
        Files.writeString(ws.resolve("kb/returns.md"), "# Returns\n\nItems can be returned within 30 days.");
        Files.writeString(ws.resolve("not-a-config.yaml"), "hello: world\n");
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "openapi");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    final HttpClient http = HttpClient.newHttpClient();
    final List<String> problems = new ArrayList<>();
    JsonNode spec;

    HttpResponse<String> call(String method, String path, Object body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + ADMIN);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body.toString()));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** Calls the API and checks the response against the schema the spec gives for it. */
    JsonNode check(String method, String template, String path, Object body) throws Exception {
        var res = call(method, "/api/v1" + path, body);
        String at = method + " " + template + " -> " + res.statusCode();
        JsonNode op = spec.path("paths").path("/api/v1" + template).path(method.toLowerCase());
        assertThat(op.isMissingNode()).as(at + " is in the spec").isFalse();
        JsonNode response = op.path("responses").path(String.valueOf(res.statusCode()));
        assertThat(response.isMissingNode()).as(at + " is documented: " + res.body()).isFalse();
        JsonNode content = response.path("content");
        JsonNode schema = content.isEmpty() ? null : content.iterator().next().path("schema");
        JsonNode value = Json.parse(res.body());
        ObjectNode root = Json.object();
        root.set("components", spec.path("components"));
        root.set("allOf", Json.array().add(schema));
        SchemaValidator.validate(root, value).forEach(p -> problems.add(at + ": " + p));
        return value;
    }

    @Test
    void theCommittedSpecMatchesTheServerAndRealResponsesMatchTheSpec() throws Exception {
        var res = call("GET", "/api/v1/openapi.json", null);
        assertThat(res.statusCode()).isEqualTo(200);
        spec = Json.parse(res.body());
        String pretty = Json.MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(spec) + "\n";
        if (Boolean.getBoolean("openapi.update")) {
            Files.createDirectories(SPEC.getParent());
            Files.writeString(SPEC, pretty);
        }
        assertThat(Json.parse(Files.readString(SPEC))).as("docs/openapi/v1.json is out of date; run with -Dopenapi.update=true").isEqualTo(spec);

        check("GET", "/me", "/me", null);
        assertThat(check("GET", "/configs", "/configs", null)).extracting(c -> c.path("path").asString()).contains("canary.yaml").doesNotContain("not-a-config.yaml");
        String base = check("POST", "/gate", "/gate", "{\"config\":\"security.yaml\"}").path("experimentId").asString();
        String next = check("POST", "/gate", "/gate", "{\"config\":\"security.yaml\"}").path("experimentId").asString();
        check("POST", "/runs", "/runs", "{\"config\":\"security.yaml\"}");
        check("PUT", "/baselines/{name}", "/baselines/main", "{\"experimentId\":\"" + base + "\"}");
        assertThat(call("PUT", "/api/v1/baselines/main", "{\"experimentId\":\"nope\"}").statusCode()).isEqualTo(404);
        check("GET", "/baselines", "/baselines", null);
        check("GET", "/experiments", "/experiments", null);
        check("GET", "/experiments/{id}", "/experiments/" + base, null);
        check("GET", "/experiments/{id}/results", "/experiments/" + base + "/results", null);
        check("GET", "/compare", "/compare?baseline=" + base + "&current=" + next, null);
        check("PUT", "/schedules/{name}", "/schedules/nightly", "{\"configPath\":\"security.yaml\",\"baseline\":\"main\",\"cron\":\"0 0 2 * * *\"}");
        check("POST", "/schedules/{name}/run", "/schedules/nightly/run", null);
        check("GET", "/schedules", "/schedules", null);
        check("GET", "/alerts", "/alerts", null);
        check("POST", "/reviews", "/reviews", "{\"experimentId\":\"" + base + "\",\"config\":\"security.yaml\",\"sampleRate\":1}");
        JsonNode queue = check("GET", "/reviews", "/reviews", null);
        if (!queue.isEmpty()) {
            String item = queue.get(0).path("id").asString();
            check("PUT", "/reviews/{id}/label", "/reviews/" + item + "/label", "{\"pass\":true}");
            check("GET", "/reviews/{id}", "/reviews/" + item, null);
        }
        check("GET", "/calibrations", "/calibrations", null);
        String key = check("POST", "/keys", "/keys", "{\"name\":\"ci\",\"role\":\"VIEWER\"}").path("id").asString();
        check("GET", "/keys", "/keys", null);
        check("DELETE", "/keys/{id}", "/keys/" + key, null);
        check("GET", "/audit", "/audit", null);
        check("GET", "/usage", "/usage", null);
        check("GET", "/retention", "/retention", null);
        check("GET", "/providers", "/providers", null);

        catalog.register(ScriptedModel.of("test:echo", r -> "{\"category\":\"refund\"}"));
        check("PUT", "/knowledge-bases/{name}", "/knowledge-bases/policies", "{\"folder\":\"kb\",\"access\":[\"support\"]}");
        check("GET", "/knowledge-bases", "/knowledge-bases", null);
        assertThat(check("POST", "/knowledge-bases/{name}/search", "/knowledge-bases/policies/search", "{\"query\":\"returns\"}")).isEmpty();
        assertThat(check("POST", "/knowledge-bases/{name}/search", "/knowledge-bases/policies/search", "{\"query\":\"returns\",\"groups\":[\"support\"]}")).isNotEmpty();
        check("POST", "/agents", "/agents", """
                {"kind":"api","api":{"name":"triage","version":"1","route":{"fallback":["test:echo"]},"outputSchema":{"type":"object"}}}""");
        check("POST", "/agents", "/agents", """
                {"kind":"agentic","agent":{"name":"helper","version":"1","route":{"fallback":["test:echo"]}}}""");
        check("GET", "/agents", "/agents", null);
        check("GET", "/agents/{name}", "/agents/triage", null);
        String request = check("POST", "/agents/{name}/invoke", "/agents/triage/invoke", "{\"prompt\":\"classify\"}").path("requestId").asString();
        check("GET", "/traces/{id}", "/traces/" + request, null);
        check("GET", "/traces", "/traces", null);
        String run = check("POST", "/agents/{name}/runs", "/agents/helper/runs", "{\"task\":\"help\"}").path("runId").asString();
        for (int i = 0; i < 50 && "running".equals(check("GET", "/agent-runs/{id}", "/agent-runs/" + run, null).path("status").asString()); i++) {
            Thread.sleep(50);
        }
        assertThat(check("GET", "/agent-runs", "/agent-runs?agent=helper", null)).hasSize(1);
        assertThat(check("GET", "/agent-runs", "/agent-runs?agent=help_r", null)).isEmpty();
        check("DELETE", "/agent-runs/{id}", "/agent-runs/" + run, null);

        assertThat(problems).isEmpty();
    }

    @Test
    void onlyListedOriginsMayCallTheApiFromABrowser() throws Exception {
        for (String origin : List.of("https://ui.example.com", "https://evil.example.com")) {
            var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/me")).header("Origin", origin)
                    .header("Access-Control-Request-Method", "GET").header("Access-Control-Request-Headers", "authorization")
                    .method("OPTIONS", HttpRequest.BodyPublishers.noBody()).build();
            var res = http.send(req, HttpResponse.BodyHandlers.ofString());
            boolean listed = origin.equals("https://ui.example.com");
            assertThat(res.statusCode()).isEqualTo(listed ? 200 : 403);
            assertThat(res.headers().firstValue("Access-Control-Allow-Origin").isPresent()).isEqualTo(listed);
        }
        var anonymous = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/openapi.json")).build();
        assertThat(http.send(anonymous, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
    }
}
