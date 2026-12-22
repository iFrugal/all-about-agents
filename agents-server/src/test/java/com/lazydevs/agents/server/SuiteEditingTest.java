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
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.json.Json;

/** Eval suites edited over the API: checked, never overwriting someone else's change, and never given shell or env access. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:suites;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class SuiteEditingTest {

    static Path ws;
    static final String CMD = """
            name: shell
            dataset: datasets/d.jsonl
            target: {type: agent, options: {agent: a}}
            scorers:
              - {name: c, type: command, config: {command: [echo, hi]}}
            """;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-suites");
        Files.createDirectories(ws.resolve("datasets"));
        Files.writeString(ws.resolve("datasets/d.jsonl"), "{\"id\":\"c1\",\"input\":\"hi\",\"expectations\":{\"contains\":\"hi\"}}\n");
        Files.writeString(ws.resolve("shell.yaml"), CMD);
        Path outside = Files.createTempDirectory("agents-outside");
        Files.writeString(outside.resolve("secret.yaml"), "name: not yours\n");
        Files.createSymbolicLink(ws.resolve("link"), outside);
        Files.createSymbolicLink(ws.resolve("link.yaml"), outside.resolve("secret.yaml"));
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "suites");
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

    static String save(String path, String yaml, String base) {
        var o = Json.object().put("path", path).put("yaml", yaml);
        if (base != null) o.put("baseHash", base);
        return Json.write(o);
    }

    @Test
    void suitesAreEditedSafely() throws Exception {
        String yaml = """
                name: greet
                dataset: datasets/d.jsonl
                target: {type: agent, options: {agent: a}}
                scorers:
                  - {name: has-hi, type: contains}
                """;
        var created = call("PUT", "/api/v1/suites", ADMIN, save("suites/greet.yaml", yaml, null));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(400); // the folder does not exist
        created = call("PUT", "/api/v1/suites", ADMIN, save("greet.yaml", yaml, null));
        assertThat(created.statusCode()).as(created.body()).isEqualTo(200);
        String hash = Json.parse(created.body()).path("hash").asString();
        assertThat(Files.readString(ws.resolve("greet.yaml"))).isEqualTo(yaml);
        assertThat(call("GET", "/api/v1/configs", ADMIN, null).body()).contains("greet.yaml");

        var read = Json.parse(call("GET", "/api/v1/suites/source?path=greet.yaml", ADMIN, null).body());
        assertThat(read.path("hash").asString()).isEqualTo(hash);
        String edited = yaml.replace("name: greet", "name: greet-v2");
        var ok = call("PUT", "/api/v1/suites", ADMIN, save("greet.yaml", edited, hash));
        assertThat(ok.statusCode()).as(ok.body()).isEqualTo(200);
        // A second save from the old version is refused, as is creating over an existing file.
        assertThat(call("PUT", "/api/v1/suites", ADMIN, save("greet.yaml", yaml, hash)).statusCode()).isEqualTo(409);
        assertThat(call("PUT", "/api/v1/suites", ADMIN, save("greet.yaml", yaml, null)).statusCode()).isEqualTo(409);

        record Bad(String path, String yaml, int status, String error) {}
        for (var b : List.of(
                new Bad("bad.yaml", "name: x\ndataset: datasets/d.jsonl\ntarget: {type: agent}\nscorers: []\n", 400, "at least one scorer"),
                new Bad("bad.yaml", "name: x\ndataset: datasets/missing.jsonl\ntarget: {type: agent}\nscorers: [{type: contains}]\n", 400, "not a file in the workspace"),
                new Bad("bad.yaml", "name: x\ndataset: ../../etc/passwd\ntarget: {type: agent}\nscorers: [{type: contains}]\n", 400, "not a file in the workspace"),
                new Bad("bad.yaml", CMD, 400, "command scorer"),
                new Bad("bad.yaml", "name: x\ndataset: datasets/d.jsonl\ntarget: {type: http, url: 'http://169.254.169.254/'}\nscorers: [{type: contains}]\n", 400, "http target"),
                new Bad("bad.yaml", yaml.replace("greet", "${env:AGENTS_SECRETS_KEY}"), 400, "environment variables"),
                new Bad("../outside.yaml", yaml, 400, "workspace"),
                new Bad("bad.json", yaml, 400, ".yaml"),
                new Bad("bad.yaml", "{not yaml", 400, "valid"),
                new Bad("bad.yaml", yaml + "trials: [\n", 400, "the config line"),
                new Bad("bad.yaml", yaml + "trials: many\n", 400, "line 6: trials has a value of the wrong type"),
                new Bad("bad.yaml", yaml.replace("datasets/d.jsonl", "/etc/hosts"), 400, "not a file in the workspace"),
                new Bad("link/new.yaml", yaml, 400, "workspace"),
                new Bad("link.yaml", yaml, 400, "workspace"))) {
            var res = call("PUT", "/api/v1/suites", ADMIN, save(b.path(), b.yaml(), null));
            assertThat(res.statusCode()).as(b.yaml()).isEqualTo(b.status());
            assertThat(res.body()).as(b.yaml()).contains(b.error());
        }
        assertThat(Files.exists(ws.resolve("bad.yaml"))).isFalse();
        for (String outside : List.of("../outside.yaml", "link.yaml", "link/secret.yaml", "/etc/hosts.yaml")) {
            var res = call("GET", "/api/v1/suites/source?path=" + outside, ADMIN, null);
            assertThat(res.statusCode()).as(outside + res.body()).isEqualTo(400);
        }
        // A suite that already runs a command stays a file-only suite.
        String shellHash = Json.parse(call("GET", "/api/v1/suites/source?path=shell.yaml", ADMIN, null).body()).path("hash").asString();
        var shell = call("PUT", "/api/v1/suites", ADMIN, save("shell.yaml", yaml.replace("greet", "shell"), shellHash));
        assertThat(shell.statusCode()).isEqualTo(400);
        assertThat(shell.body()).contains("only be changed in the workspace files");
        assertThat(call("GET", "/api/v1/suites/source?path=nope.yaml", ADMIN, null).statusCode()).isEqualTo(404);

        // Editors and viewers read suites but only an admin saves them; saves are audited.
        String editor = Json.parse(call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"e\",\"role\":\"EDITOR\"}").body()).path("key").asString();
        assertThat(call("GET", "/api/v1/suites/source?path=greet.yaml", editor, null).statusCode()).isEqualTo(200);
        assertThat(call("PUT", "/api/v1/suites", editor, save("other.yaml", yaml, null)).statusCode()).isEqualTo(403);
        assertThat(call("GET", "/api/v1/audit?limit=50", ADMIN, null).body()).contains("suite.create").contains("suite.update");
    }
}
