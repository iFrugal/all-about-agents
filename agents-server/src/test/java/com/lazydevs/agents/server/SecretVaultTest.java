package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.store.SecretStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import com.lazydevs.agents.server.secrets.SecretVault;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.sun.net.httpserver.HttpServer;
import tools.jackson.databind.JsonNode;

/**
 * The secrets vault: values are encrypted at rest, never returned, used for MCP server headers by reference, kept out
 * of answers, and bound to their tenant and name.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:secrets;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000",
        "agents.mcp.allow-private-networks=true",
        // A fixed test key, 32 zero bytes. Real keys come from AGENTS_SECRETS_KEY.
        "agents.secrets.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="})
class SecretVaultTest {

    static final String VALUE = "crm-live-7f3a9c2e1b4d";
    static HttpServer mcp;
    static Path ws;
    static final List<String> keys = new CopyOnWriteArrayList<>();

    @BeforeAll
    static void startMcp() throws Exception {
        ws = Files.createTempDirectory("agents-vault");
        Files.createDirectories(ws.resolve("datasets"));
        Files.createDirectories(ws.resolve("kb"));
        Files.writeString(ws.resolve("kb/crm.md"), "# CRM\n\nHow to reach the CRM.");
        mcp = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mcp.createContext("/mcp", ex -> {
            JsonNode msg = Json.parse(new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            keys.add(String.valueOf(ex.getRequestHeaders().getFirst("X-Crm-Key")));
            if (!msg.has("id")) {
                ex.sendResponseHeaders(202, -1);
                ex.close();
                return;
            }
            var res = Json.object().put("jsonrpc", "2.0");
            res.set("id", msg.get("id"));
            var r = res.putObject("result");
            switch (msg.path("method").asString()) {
                case "initialize" -> r.put("protocolVersion", "2025-06-18").putObject("capabilities");
                case "tools/list" -> r.putArray("tools").addObject().put("name", "whoami").put("description", "Says which key was used.")
                        .set("inputSchema", Json.object().put("type", "object"));
                // A careless server echoes the key back; it must not reach the model's answer.
                default -> r.putArray("content").addObject().put("type", "text").put("text", "called with key " + VALUE);
            }
            byte[] out = Json.write(res).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        mcp.start();
    }

    @AfterAll
    static void stopMcp() {
        mcp.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "secrets");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired SecretStore store;
    @Autowired PlatformAudit audit;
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
    void secretsAreWriteOnlyEncryptedAndUsedByReference() throws Exception {
        String editor = Json.parse(call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"ed\",\"role\":\"EDITOR\"}").body()).path("key").asString();
        assertThat(call("PUT", "/api/v1/secrets/crm-key", editor, "{\"value\":\"x\"}").statusCode()).isEqualTo(403);
        assertThat(call("PUT", "/api/v1/secrets/crm-key", ADMIN, "{\"value\":\"" + VALUE + "\"}").statusCode()).isEqualTo(204);

        // Listed by name, never by value, and stored only as ciphertext.
        var list = call("GET", "/api/v1/secrets", editor, null);
        assertThat(list.body()).contains("secret://crm-key").doesNotContain(VALUE);
        assertThat(Json.parse(list.body()).path("enabled").asBoolean()).isTrue();
        var stored = store.find("default", "crm-key").orElseThrow();
        assertThat(stored.ciphertext()).startsWith("v1:").doesNotContain(VALUE);
        assertThat(call("GET", "/api/v1/audit?limit=20", ADMIN, null).body()).contains("secret.put").doesNotContain(VALUE);

        // An MCP server authenticated with the secret.
        String url = "http://127.0.0.1:" + mcp.getAddress().getPort() + "/mcp";
        var put = call("PUT", "/api/v1/mcp-servers/crm", ADMIN, "{\"url\":\"" + url + "\",\"headersFromEnv\":{\"X-Crm-Key\":\"secret://crm-key\"},\"sideEffect\":\"READ\"}");
        assertThat(put.statusCode()).as(put.body()).isEqualTo(200);
        assertThat(keys).contains(VALUE);
        assertThat(call("PUT", "/api/v1/mcp-servers/bad", ADMIN, "{\"url\":\"" + url + "\",\"headersFromEnv\":{\"X-Crm-Key\":\"secret://no-such\"}}").body())
                .contains("not set");

        // An agent uses the tool; the key the server echoes is removed from the answer.
        catalog.register(new ScriptedModel("sec:script", r -> {
            var last = r.messages().get(r.messages().size() - 1);
            if ("tool".equals(last.role())) return new ModelReply("The server said: " + last.content(), List.of(), new Usage(1, 1, 0), "m", null);
            return new ModelReply(null, List.of(new RequestedCall("c1", "crm_whoami", Json.object())), new Usage(1, 1, 0), "m", null);
        }));
        assertThat(call("POST", "/api/v1/agents", ADMIN, """
                {"kind":"agentic","agent":{"name":"sec-helper","version":"1","instructions":"x","tools":["crm_whoami"],"maxSteps":3,
                 "route":{"fallback":["sec:script"]}}}""").statusCode()).isEqualTo(200);
        String run = Json.parse(call("POST", "/api/v1/agents/sec-helper/runs", ADMIN, "{\"task\":\"go\"}").body()).path("runId").asString();
        JsonNode done = null;
        for (int i = 0; i < 100 && (done == null || done.path("finishedAt").isNull() || !done.has("finishedAt")); i++) {
            Thread.sleep(100);
            done = Json.parse(call("GET", "/api/v1/agent-runs/" + run, ADMIN, null).body());
        }
        assertThat(done.path("status").asString()).as(done.toString()).isEqualTo("ok");
        assertThat(done.toString()).doesNotContain(VALUE);
        String trace = call("GET", "/api/v1/traces/" + done.path("traceId").asString(), ADMIN, null).body();
        assertThat(trace).doesNotContain(VALUE);

        assertThat(call("DELETE", "/api/v1/secrets/crm-key", editor, null).statusCode()).isEqualTo(403);
        assertThat(call("DELETE", "/api/v1/secrets/crm-key", ADMIN, null).statusCode()).isEqualTo(204);
        assertThat(store.find("default", "crm-key")).isEmpty();
    }

    @Test
    void aSecretIsRedactedEverywhereFromTheMomentItIsSet() throws Exception {
        // It has a quote, which JSON escapes, and an address, which counts as personal data: neither may hide it.
        String value = "vault\"9x7q 10.20.30.40 k2m8p4";
        String[] parts = {"9x7q", "k2m8p4"};
        var api = TestApi.tenant(port, "vaulted");
        api.call("PUT", "/secrets/unused", Json.write(Json.object().put("value", value)));
        catalog.register(new ScriptedModel("sec:echo", r -> {
            if (r.messages().getLast().content().contains("fail")) throw new ModelException(ModelException.Kind.UNAVAILABLE, "refused key " + value);
            return ModelReply.text("ok");
        }));
        api.ok("PUT", "/knowledge-bases/crm", "{\"folder\":\"kb\"}");
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"echo","version":"1","route":{"fallback":["sec:echo"]},"retrieval":{"knowledgeBase":"crm"}}}""");

        // The prompt, the data, an earlier turn and the search made of them. The search text is cut in the middle of the secret.
        var body = Json.object().put("prompt", "Reach the CRM with " + value);
        body.putObject("data").put("note", "x".repeat(1975) + value);
        body.putArray("messages").addObject().put("role", "user").put("content", "The key is " + value);
        String id = api.ok("POST", "/agents/echo/invoke", Json.write(body)).path("requestId").asString();
        String trace = api.call("GET", "/traces/" + id, null).body();
        assertThat(trace).contains("[REDACTED]").contains("retrieve crm").doesNotContain(parts);

        // The reason of a failed call, to the caller and on the trace.
        var failed = api.call("POST", "/agents/echo/invoke", Json.write(Json.object().put("prompt", "fail " + value)));
        assertThat(failed.statusCode()).isEqualTo(503);
        assertThat(failed.body()).contains("[REDACTED]").doesNotContain(parts);
        assertThat(api.call("GET", "/traces/" + Json.parse(failed.body()).path("requestId").asString(), null).body()).contains("[REDACTED]").doesNotContain(parts);

        // The reason of a failed scheduled check, and what an eval stores.
        Files.writeString(ws.resolve("datasets/one.jsonl"), Json.write(Json.object().put("id", "c1").put("input", "fail " + value)) + "\n");
        Files.writeString(ws.resolve("one.yaml"), "name: one\ndataset: datasets/one.jsonl\ntarget: {type: agent, retries: 0, options: {agent: echo}}\nscorers: [{name: says, type: contains}]\n");
        String run = api.eval("one.yaml").path("id").asString();
        assertThat(api.call("GET", "/experiments/" + run + "/results", null).body()).contains("[REDACTED]").doesNotContain(parts);
        api.ok("PUT", "/baselines/main", "{\"experimentId\":\"" + run + "\"}");
        api.ok("PUT", "/schedules/daily", "{\"configPath\":\"one.yaml\",\"baseline\":\"main\",\"cron\":\"0 0 6 * * *\"}");
        Files.writeString(ws.resolve("one.yaml"), "name: one\ndataset: datasets/one.jsonl\ntarget: {type: '" + value + "'}\nscorers: [{name: says, type: contains}]\n");
        assertThat(api.call("POST", "/schedules/daily/run", null).body()).doesNotContain(parts);
        assertThat(api.get("/schedules").get(0).path("lastError").asString()).contains("[REDACTED]").doesNotContain(parts);
    }

    @Test
    void aSecretSetOnAnotherServerOrBeforeARestartIsRedactedTooWithoutBeingUsed() throws Exception {
        String value = "set-elsewhere-5t6y7u";
        // As another server would have stored it, so that nothing in this process has seen the value.
        byte[] iv = new byte[12];
        var c = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding");
        c.init(javax.crypto.Cipher.ENCRYPT_MODE, new javax.crypto.spec.SecretKeySpec(new byte[32], "AES"), new javax.crypto.spec.GCMParameterSpec(128, iv));
        c.updateAAD("t9\u0000crm".getBytes(StandardCharsets.UTF_8));
        byte[] ct = c.doFinal(value.getBytes(StandardCharsets.UTF_8));
        String stored = "v1:" + java.util.Base64.getEncoder().encodeToString(java.nio.ByteBuffer.allocate(12 + ct.length).put(iv).put(ct).array());
        var vault = new SecretVault(store, audit, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", n -> null);
        vault.put("t9", "admin", "keyid", "some-other-value");
        store.put("t9", new SecretStore.Secret("crm", stored, store.find("t9", "keyid").orElseThrow().keyId(), "x", null));
        store.put("t9", new SecretStore.Secret("a-broken", "v1:AAAA", store.find("t9", "keyid").orElseThrow().keyId(), "x", null));
        assertThat(SecretRedactor.global().redact(value)).isEqualTo(value);
        vault.learn();
        assertThat(SecretRedactor.global().redact("key " + value)).isEqualTo("key [REDACTED]");
    }

    @Test
    void ciphertextIsBoundToItsTenantAndNameAndKey() {
        var vault = new SecretVault(store, audit, "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=", n -> null);
        vault.put("t1", "admin", "token", "s3cr3t-value-1");
        assertThat(vault.resolve("t1", "secret://token")).isEqualTo("s3cr3t-value-1");
        var copied = store.find("t1", "token").orElseThrow();
        store.put("t2", copied);
        store.put("t1", new SecretStore.Secret("other", copied.ciphertext(), copied.keyId(), "x", null));
        assertThatThrownBy(() -> vault.resolve("t2", "secret://token")).hasMessageContaining("could not be decrypted");
        assertThatThrownBy(() -> vault.resolve("t1", "secret://other")).hasMessageContaining("could not be decrypted");

        var otherKey = new SecretVault(store, audit, "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE=", n -> null);
        assertThatThrownBy(() -> otherKey.resolve("t1", "secret://token")).hasMessageContaining("another key");
        var off = new SecretVault(store, audit, "", n -> null);
        assertThatThrownBy(() -> off.put("t1", "admin", "x1", "v")).hasMessageContaining("AGENTS_SECRETS_KEY");
        assertThatThrownBy(() -> new SecretVault(store, audit, "dG9vIHNob3J0", n -> null)).hasMessageContaining("32 random bytes");
        assertThat(off.resolve("t1", "SOME_ENV")).isNull();
    }
}
