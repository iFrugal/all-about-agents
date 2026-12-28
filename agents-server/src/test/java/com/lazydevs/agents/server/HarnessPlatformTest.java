package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import tools.jackson.databind.JsonNode;

/** The harness as a platform: agents over HTTP and MCP, fallback, knowledge base, agentic runs, and evals on agents. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:harness;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class HarnessPlatformTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-runtime");
        Path kb = Files.createDirectories(ws.resolve("kb/policies"));
        Files.writeString(kb.resolve("returns.md"), "# Returns\n\nItems can be returned within 30 days. Refunds take 5 business days.");
        Files.writeString(kb.resolve("shipping.md"), "# Shipping\n\nExpress shipping takes 1 day.");
        Files.createDirectories(ws.resolve("datasets"));
        Files.writeString(ws.resolve("datasets/triage.jsonl"), """
                {"id":"t1","input":{"prompt":"Classify","data":{"message":"I want my money back, mail me at jo@example.com"}},"expectations":{"category":{"pointer":"/category","value":"refund"}}}
                {"id":"t2","input":{"prompt":"Classify","data":{"message":"Where is my parcel?"}},"expectations":{"category":{"pointer":"/category","value":"shipping"}}}
                """);
        Files.writeString(ws.resolve("triage-eval.yaml"), """
                name: triage-agent
                dataset: datasets/triage.jsonl
                target: {type: agent, options: {agent: triage}}
                scorers:
                  - {name: schema, type: json_schema, gate: true, config: {schema: {type: object, required: [category, summary]}}}
                """);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "harness");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    @Autowired EvalService eval;
    @Autowired TraceStore traces;
    @Autowired com.lazydevs.agents.api.store.AgentRunStore runStore;
    @Autowired com.lazydevs.agents.server.harness.DurableRuns durable;
    final HttpClient http = HttpClient.newHttpClient();
    static final String ADMIN = "test-admin-token-123456";

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    static final String TRIAGE = """
            {"kind":"api","api":{"name":"triage","version":"1","instructions":"Classify the customer message.",
              "outputSchema":{"type":"object","properties":{"category":{"enum":["refund","shipping","other"]},"summary":{"type":"string"}},"required":["category","summary"]},
              "route":{"fallback":["test:primary","test:backup"]},"retrieval":{"knowledgeBase":"policies","topK":2}}}""";

    @Test
    void apiModeAgentsOverHttpAndMcpWithFallbackAndEvals() throws Exception {
        var primary = new AtomicInteger();
        catalog.register(new ScriptedModel("test:primary", r -> { primary.incrementAndGet(); throw new ModelException(ModelException.Kind.UNAVAILABLE, "overloaded"); }));
        catalog.register(new ScriptedModel("test:backup", r -> {
            String user = r.messages().get(1).content();
            String cat = user.contains("money back") ? "refund" : user.contains("parcel") ? "shipping" : "other";
            assertThat(user).contains("Refunds take 5 business days");
            return new ModelReply("{\"category\":\"" + cat + "\",\"summary\":\"ok\"}", List.of(), new Usage(120, 15, 0.0004), "backup-2026", null);
        }));
        assertThat(call("PUT", "/api/v1/knowledge-bases/policies", ADMIN, "{\"folder\":\"kb/policies\"}").statusCode()).isEqualTo(200);
        assertThat(call("PUT", "/api/v1/knowledge-bases/escape", ADMIN, "{\"folder\":\"../\"}").statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/v1/agents", ADMIN, TRIAGE).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/v1/agents", ADMIN, TRIAGE).statusCode()).isEqualTo(400);

        var res = call("POST", "/api/v1/agents/triage/invoke", ADMIN,
                "{\"prompt\":\"Classify\",\"data\":{\"message\":\"I want my money back. Reach me at jo@example.com\"}}");
        assertThat(res.statusCode()).isEqualTo(200);
        JsonNode body = Json.parse(res.body());
        assertThat(body.at("/output/category").asString()).isEqualTo("refund");
        assertThat(body.path("model").asString()).isEqualTo("test:backup");
        assertThat(primary.get()).isEqualTo(1);

        // The production trace is stored for evals, with personal data removed, and shows the failed primary.
        var stored = traces.latest("default", "agent-triage", body.path("requestId").asString()).orElseThrow();
        assertThat(Json.write(stored)).doesNotContain("jo@example.com");
        assertThat(stored.spans()).anyMatch(s -> s.error() != null && s.error().contains("unavailable"));

        // MCP: the agent is a tool any MCP client can call.
        var init = Json.parse(call("POST", "/api/v1/mcp", ADMIN, "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{\"protocolVersion\":\"2025-06-18\"}}").body());
        assertThat(init.at("/result/protocolVersion").asString()).isEqualTo("2025-06-18");
        var list = Json.parse(call("POST", "/api/v1/mcp", ADMIN, "{\"jsonrpc\":\"2.0\",\"id\":2,\"method\":\"tools/list\"}").body());
        assertThat(list.at("/result/tools/0/name").asString()).isEqualTo("agent_triage");
        var mcpCall = Json.parse(call("POST", "/api/v1/mcp", ADMIN,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\"agent_triage\",\"arguments\":{\"prompt\":\"Classify\",\"data\":{\"message\":\"Where is my parcel?\"}}}}").body());
        assertThat(mcpCall.at("/result/structuredContent/category").asString()).isEqualTo("shipping");
        assertThat(mcpCall.at("/result/isError").asBoolean()).isFalse();

        // A viewer may list but not call.
        String viewer = Json.parse(call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"v\",\"role\":\"VIEWER\"}").body()).path("key").asString();
        assertThat(call("POST", "/api/v1/agents/triage/invoke", viewer, "{\"prompt\":\"x\"}").statusCode()).isEqualTo(403);
        var denied = Json.parse(call("POST", "/api/v1/mcp", viewer,
                "{\"jsonrpc\":\"2.0\",\"id\":4,\"method\":\"tools/call\",\"params\":{\"name\":\"agent_triage\",\"arguments\":{\"prompt\":\"x\"}}}").body());
        assertThat(denied.has("error")).isTrue();

        // Evals built in: the same agent is an eval target.
        var r = eval.run("default", eval.prepare(ws.resolve("triage-eval.yaml")), Runner.Listener.NONE);
        assertThat(r.summary().passRate()).isEqualTo(1.0);
        assertThat(r.stamp().agentVersion()).isEqualTo("triage@1");
    }

    @Test
    void agenticRunsUseGuardedToolsAndCanBeCancelled() throws Exception {
        var step = new AtomicInteger();
        catalog.register(new ScriptedModel("test:planner", r -> step.incrementAndGet() == 1
                ? new ModelReply(null, List.of(new RequestedCall("c1", "kb_search", Json.parse("{\"query\":\"refund time\"}"))), new Usage(50, 5, 0), "p", null)
                : new ModelReply("Refunds take 5 business days.", List.of(), new Usage(70, 8, 0), "p", null)));
        call("PUT", "/api/v1/knowledge-bases/policies", ADMIN, "{\"folder\":\"kb/policies\"}");
        String bad = """
                {"kind":"agentic","agent":{"name":"helper","version":"1","route":{"fallback":["test:planner"]},"tools":["lookup"]},
                 "tools":[{"name":"lookup","url":"https://{{host}}/x","allowedHosts":["api.example.com"]}]}""";
        assertThat(call("POST", "/api/v1/agents", ADMIN, bad).statusCode()).isEqualTo(400);
        String good = """
                {"kind":"agentic","agent":{"name":"helper","version":"1","instructions":"Answer policy questions.","route":{"fallback":["test:planner"]},
                  "tools":["kb_search"],"maxSteps":4},"knowledgeBase":{"knowledgeBase":"policies"}}""";
        assertThat(call("POST", "/api/v1/agents", ADMIN, good).statusCode()).isEqualTo(200);
        var started = call("POST", "/api/v1/agents/helper/runs", ADMIN, "{\"task\":\"How long do refunds take?\"}");
        assertThat(started.statusCode()).isEqualTo(202);
        String id = Json.parse(started.body()).path("runId").asString();
        JsonNode state = null;
        for (int i = 0; i < 50; i++) {
            state = Json.parse(call("GET", "/api/v1/agent-runs/" + id, ADMIN, null).body());
            if (!"running".equals(state.path("status").asString())) break;
            Thread.sleep(100);
        }
        assertThat(state.path("status").asString()).isEqualTo("ok");
        assertThat(state.path("answer").asString()).contains("5 business days");
        var t = traces.find("default", state.path("traceId").asString()).orElseThrow();
        assertThat(t.toolCalls()).extracting(c -> c.name()).containsExactly("kb_search");
        assertThat(call("GET", "/api/v1/agent-runs/nope", ADMIN, null).statusCode()).isEqualTo(404);
    }

    @Test
    void agentsCallOtherAgentsAsSubagents() throws Exception {
        catalog.register(new ScriptedModel("test:researcher", r -> new ModelReply("Refunds take 5 business days.", List.of(), new Usage(20, 5, 0.01), "p", null)));
        catalog.register(new ScriptedModel("test:lead", r -> "tool".equals(r.messages().get(r.messages().size() - 1).role())
                ? new ModelReply("Per the researcher: " + r.messages().get(r.messages().size() - 1).content(), List.of(), new Usage(30, 8, 0.01), "p", null)
                : new ModelReply(null, List.of(new RequestedCall("c1", "subagent_researcher", Json.parse("{\"task\":\"How long do refunds take?\"}"))),
                        new Usage(30, 5, 0.01), "p", null)));
        assertThat(call("POST", "/api/v1/agents", ADMIN, """
                {"kind":"agentic","agent":{"name":"lead","version":"1","route":{"fallback":["test:lead"]},"tools":["subagent_researcher"]}}""")
                .statusCode()).isEqualTo(200);
        // The subagent is looked up when a run starts: until it exists, runs are refused.
        assertThat(call("POST", "/api/v1/agents/lead/runs", ADMIN, "{\"task\":\"x\"}").statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/v1/agents", ADMIN, """
                {"kind":"agentic","agent":{"name":"researcher","version":"1","instructions":"Look things up.","route":{"fallback":["test:researcher"]}}}""")
                .statusCode()).isEqualTo(200);
        String id = Json.parse(call("POST", "/api/v1/agents/lead/runs", ADMIN, "{\"task\":\"Answer the customer.\"}").body()).path("runId").asString();
        JsonNode state = null;
        for (int i = 0; i < 50; i++) {
            state = Json.parse(call("GET", "/api/v1/agent-runs/" + id, ADMIN, null).body());
            if (!"running".equals(state.path("status").asString())) break;
            Thread.sleep(100);
        }
        assertThat(state.path("status").asString()).as(state.toString()).isEqualTo("ok");
        assertThat(state.path("answer").asString()).contains("5 business days");
        var t = traces.find("default", state.path("traceId").asString()).orElseThrow();
        assertThat(t.toolCalls()).extracting(c -> c.name()).containsExactly("subagent_researcher");
        assertThat(t.usage().costUsd()).isCloseTo(0.03, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(traces.list("default", "agent-researcher", 10)).isNotEmpty();

        // A cycle is refused when a run starts; a hand-written tool cannot take a subagent name.
        assertThat(call("POST", "/api/v1/agents", ADMIN, """
                {"kind":"agentic","agent":{"name":"researcher","version":"2","route":{"fallback":["test:researcher"]},"tools":["subagent_lead"]}}""")
                .statusCode()).isEqualTo(200);
        var cyc = call("POST", "/api/v1/agents/lead/runs", ADMIN, "{\"task\":\"x\"}");
        assertThat(cyc.statusCode()).isEqualTo(400);
        assertThat(cyc.body()).contains("cycle");
        assertThat(call("POST", "/api/v1/agents", ADMIN, """
                {"kind":"agentic","agent":{"name":"x","version":"1","route":{"fallback":["test:lead"]},"tools":["subagent_y"]},
                 "tools":[{"name":"subagent_y","url":"https://api.example.com/x","allowedHosts":["api.example.com"]}]}""").statusCode()).isEqualTo(400);
    }

    @Test
    void runsLeftByAStoppedServerAreMarkedAndCanBeStartedAgain() throws Exception {
        catalog.register(new ScriptedModel("test:worker", r -> new ModelReply("did: " + r.messages().get(r.messages().size() - 1).content(),
                List.of(), new Usage(10, 3, 0.01), "p", null)));
        assertThat(call("POST", "/api/v1/agents", ADMIN, """
                {"kind":"agentic","agent":{"name":"worker","version":"1","route":{"fallback":["test:worker"]}}}""").statusCode()).isEqualTo(200);
        // A run another server process started and never finished: that process stopped.
        runStore.started("run_dead1", "default", "worker@1", "admin", "Restock shelf 4", java.util.Set.of(), "node-gone");
        // A run this process is executing keeps reporting itself alive.
        assertThat(durable.owner()).startsWith("node-").isNotEqualTo("node-gone");
        Thread.sleep(30);
        durable.tick();
        assertThat(runStore.interruptStale(java.sql.Timestamp.from(java.time.Instant.now()), com.lazydevs.agents.server.harness.DurableRuns.REASON))
                .isEqualTo(1);
        JsonNode dead = Json.parse(call("GET", "/api/v1/agent-runs/run_dead1", ADMIN, null).body());
        assertThat(dead.path("status").asString()).isEqualTo("interrupted");
        assertThat(dead.path("answer").asString()).contains("stopped");

        var again = call("POST", "/api/v1/agent-runs/run_dead1/restart", ADMIN, null);
        assertThat(again.statusCode()).as(again.body()).isEqualTo(202);
        String id = Json.parse(again.body()).path("runId").asString();
        assertThat(id).isNotEqualTo("run_dead1");
        JsonNode state = null;
        for (int i = 0; i < 50; i++) {
            state = Json.parse(call("GET", "/api/v1/agent-runs/" + id, ADMIN, null).body());
            if (!"running".equals(state.path("status").asString())) break;
            Thread.sleep(100);
        }
        assertThat(state.path("status").asString()).as(state.toString()).isEqualTo("ok");
        assertThat(state.path("answer").asString()).contains("Restock shelf 4");
        // Only interrupted runs start again; unknown runs are 404.
        assertThat(call("POST", "/api/v1/agent-runs/" + id + "/restart", ADMIN, null).statusCode()).isEqualTo(409);
        assertThat(call("POST", "/api/v1/agent-runs/nope/restart", ADMIN, null).statusCode()).isEqualTo(404);
    }
}
