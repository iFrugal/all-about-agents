package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.DeltaSink;
import com.lazydevs.agents.runtime.model.ModelClient;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ScriptedModel;

import tools.jackson.databind.JsonNode;

/**
 * The live harness over HTTP: the approval inbox (approve, deny, expire, cancel, separation of duties), a run's
 * events as Server-Sent Events, streaming API-mode calls, and LLM rate limits from configuration.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, classes = {AllAboutAgentsApplication.class, LiveHarnessTest.ThreadProbe.class}, properties = {
        "spring.datasource.url=jdbc:h2:mem:live;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000",
        "agents.approvals.timeout=PT3S",
        "agents.approvals.poll=PT0.1S",
        "agents.approvals.allow-self-approval=false",
        "agents.llm.limits.max-wait=PT0S",
        "agents.llm.limits.rules[0].provider=limited",
        "agents.llm.limits.rules[0].requests-per-minute=2"})
class LiveHarnessTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-live");
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "live");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    @Autowired TraceStore traces;
    final HttpClient http = HttpClient.newHttpClient();
    static final String ADMIN = "test-admin-token-123456";
    static final String SECRET = "sk-ant-api03-abcdefghijklmnopqrstuvwxyz0123";

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        return call(method, path, token, body, null);
    }

    HttpResponse<String> call(String method, String path, String token, String body, String lastEventId) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json")
                .timeout(Duration.ofSeconds(30));
        if (token != null) b.header("Authorization", "Bearer " + token);
        if (lastEventId != null) b.header("Last-Event-ID", lastEventId);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    String key(String role) throws Exception {
        return Json.parse(call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"" + role.toLowerCase() + "\",\"role\":\"" + role + "\"}").body()).path("key").asString();
    }

    JsonNode waitFor(String path, Predicate<JsonNode> done) throws Exception {
        JsonNode last = null;
        for (int i = 0; i < 100; i++) {
            last = Json.parse(call("GET", path, ADMIN, null).body());
            if (done.test(last)) return last;
            Thread.sleep(100);
        }
        throw new AssertionError("timed out waiting on " + path + ": " + last);
    }

    JsonNode pendingFor(String runId) throws Exception {
        JsonNode list = waitFor("/api/v1/approvals", l -> {
            for (JsonNode a : l) if (runId.equals(a.path("runId").asString())) return true;
            return false;
        });
        for (JsonNode a : list) if (runId.equals(a.path("runId").asString())) return a;
        throw new AssertionError();
    }

    JsonNode finished(String runId) throws Exception {
        return waitFor("/api/v1/agent-runs/" + runId, s -> !s.path("finishedAt").isNull() && s.has("finishedAt"));
    }

    String start(String task) throws Exception {
        var r = call("POST", "/api/v1/agents/refunder/runs", ADMIN, "{\"task\":\"" + task + "\"}");
        assertThat(r.statusCode()).isEqualTo(202);
        return Json.parse(r.body()).path("runId").asString();
    }

    /** SSE events as (name, data) pairs. */
    record Sse(String id, String name, JsonNode data) {}

    static List<Sse> parseSse(String body) {
        List<Sse> out = new ArrayList<>();
        for (String block : body.split("\n\n")) {
            String id = null, name = "message";
            StringBuilder data = new StringBuilder();
            for (String line : block.split("\n")) {
                if (line.startsWith("id:")) id = line.substring(3).strip();
                else if (line.startsWith("event:")) name = line.substring(6).strip();
                else if (line.startsWith("data:")) data.append(line.substring(5));
            }
            if (!data.isEmpty()) out.add(new Sse(id, name, Json.parse(data.toString())));
        }
        return out;
    }

    void saveRefunder() throws Exception {
        // The model asks to refund (with a secret in the arguments), then answers after the tool result.
        catalog.register(new ScriptedModel("test:refunder", r -> {
            boolean afterTool = ChatMessage.TOOL.equals(r.messages().get(r.messages().size() - 1).role());
            return afterTool
                    ? new ModelReply("Handled the refund request.", List.of(), new Usage(30, 5, 0), "r", null)
                    : new ModelReply(null, List.of(new RequestedCall("c1", "issue_refund",
                            Json.parse("{\"order\":\"A1\",\"note\":\"token=" + SECRET + "\"}"))), new Usage(20, 5, 0), "r", null);
        }));
        String def = """
                {"kind":"agentic","agent":{"name":"refunder","version":"1","instructions":"Refund orders when asked.",
                  "route":{"fallback":["test:refunder"]},"tools":["issue_refund"],"maxSteps":4},
                 "tools":[{"name":"issue_refund","description":"Refund an order.","sideEffect":"IRREVERSIBLE","method":"POST",
                   "url":"https://payments.example.invalid/refunds/{{order}}","allowedHosts":["payments.example.invalid"],
                   "args":{"type":"object","properties":{"order":{"type":"string"},"note":{"type":"string"}},"required":["order"]}}]}""";
        var saved = call("POST", "/api/v1/agents", ADMIN, def);
        assertThat(saved.statusCode()).as(saved.body()).isIn(200, 400);
    }

    @Test
    void riskyToolCallsWaitInTheInboxForSomeoneElseToDecide() throws Exception {
        saveRefunder();
        String editor = key("EDITOR");
        String viewer = key("VIEWER");

        // Approved: the run waits, then goes on with the call.
        String run = start("Refund order A1");
        JsonNode pending = pendingFor(run);
        String id = pending.path("id").asString();
        assertThat(pending.path("tool").asString()).isEqualTo("issue_refund");
        assertThat(pending.path("sideEffect").asString()).isEqualTo("irreversible");
        assertThat(pending.path("arguments").asString()).contains("A1").contains("[REDACTED]").doesNotContain(SECRET);
        assertThat(Json.parse(call("GET", "/api/v1/agent-runs/" + run, ADMIN, null).body()).path("status").asString()).isEqualTo("waiting_approval");
        assertThat(call("GET", "/api/v1/approvals", viewer, null).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/v1/approvals/" + id + "/approve", viewer, null).statusCode()).as("viewers cannot decide").isEqualTo(403);
        assertThat(call("POST", "/api/v1/approvals/" + id + "/approve", ADMIN, null).statusCode()).as("not the person who started the run").isEqualTo(403);
        var ok = call("POST", "/api/v1/approvals/" + id + "/approve", editor, "{\"note\":\"customer confirmed\"}");
        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(Json.parse(ok.body()).path("status").asString()).isEqualTo("approved");
        assertThat(call("POST", "/api/v1/approvals/" + id + "/deny", editor, null).statusCode()).as("decided once").isEqualTo(409);
        assertThat(call("POST", "/api/v1/approvals/apr_nope/approve", editor, null).statusCode()).isEqualTo(404);
        JsonNode state = finished(run);
        assertThat(state.path("status").asString()).isEqualTo("ok");
        var trace = traces.find("default", state.path("traceId").asString()).orElseThrow();
        assertThat(trace.toolCalls()).extracting(ToolCall::name, ToolCall::decision)
                .containsExactly(org.assertj.core.groups.Tuple.tuple("issue_refund", ToolCall.ALLOWED));

        // The run's live events, replayed after it finished; Last-Event-ID resumes.
        var sse = call("GET", "/api/v1/agent-runs/" + run + "/events", viewer, null);
        assertThat(sse.headers().firstValue("Content-Type").orElse("")).startsWith("text/event-stream");
        List<Sse> events = parseSse(sse.body());
        assertThat(events).extracting(Sse::name).containsSubsequence("started", "step", "model", "tool_call", "approval_requested",
                "approval_decided", "tool_result", "step", "text", "model", "finished");
        assertThat(sse.body()).doesNotContain(SECRET);
        assertThat(events.get(events.size() - 1).data().path("status").asString()).isEqualTo("ok");
        String mid = events.get(4).id();
        List<Sse> resumed = parseSse(call("GET", "/api/v1/agent-runs/" + run + "/events", viewer, null, mid).body());
        assertThat(resumed).hasSize(events.size() - 5);
        assertThat(call("GET", "/api/v1/agent-runs/ar_missing/events", viewer, null).statusCode()).isEqualTo(404);

        // Denied: the run goes on without the call.
        String run2 = start("Refund order A1 again");
        String id2 = pendingFor(run2).path("id").asString();
        assertThat(call("POST", "/api/v1/approvals/" + id2 + "/deny", editor, "{\"note\":\"duplicate\"}").statusCode()).isEqualTo(200);
        var trace2 = traces.find("default", finished(run2).path("traceId").asString()).orElseThrow();
        assertThat(trace2.toolCalls()).extracting(ToolCall::decision).containsExactly(ToolCall.APPROVAL_DENIED);

        // Nobody decides in time: the request expires and counts as a denial.
        String run3 = start("Refund order A1 later");
        String id3 = pendingFor(run3).path("id").asString();
        var trace3 = traces.find("default", finished(run3).path("traceId").asString()).orElseThrow();
        assertThat(trace3.toolCalls()).extracting(ToolCall::decision).containsExactly(ToolCall.APPROVAL_DENIED);
        assertThat(Json.parse(call("GET", "/api/v1/approvals/" + id3, ADMIN, null).body()).path("status").asString()).isEqualTo("expired");

        // Cancelling the run withdraws its request.
        String run4 = start("Refund order A1, cancel me");
        String id4 = pendingFor(run4).path("id").asString();
        assertThat(Json.parse(call("DELETE", "/api/v1/agent-runs/" + run4, ADMIN, null).body()).path("cancelRequested").asBoolean()).isTrue();
        assertThat(finished(run4).path("status").asString()).isEqualTo("cancelled");
        assertThat(Json.parse(call("GET", "/api/v1/approvals/" + id4, ADMIN, null).body()).path("status").asString()).isEqualTo("cancelled");

        // The decided list keeps the history.
        var history = Json.parse(call("GET", "/api/v1/approvals?status=all", viewer, null).body());
        assertThat(history.size()).isGreaterThanOrEqualTo(4);
        assertThat(call("GET", "/api/v1/approvals?status=bogus", viewer, null).statusCode()).isEqualTo(400);
        var audit = call("GET", "/api/v1/audit", ADMIN, null).body();
        assertThat(audit).contains("approval.approved").contains("approval.denied").contains("approval.expired");
    }

    @Test
    void apiModeCallsStreamTheirTextThenTheValidatedResult() throws Exception {
        catalog.register(new ModelClient() {
            @Override public String id() { return "test:streamer"; }
            @Override public ModelReply complete(ModelRequest r) { throw new AssertionError("should stream"); }
            @Override public ModelReply stream(ModelRequest r, DeltaSink sink) {
                String text = "{\"category\": \"refund\", \"summary\": \"the customer wants a refund for the order, key " + SECRET + " was shared by mistake\"}";
                for (int i = 0; i < text.length(); i += 5) sink.delta(text.substring(i, Math.min(text.length(), i + 5)));
                return new ModelReply(text, List.of(), new Usage(40, 20, 0), "s", null);
            }
        });
        String def = """
                {"kind":"api","api":{"name":"streamer","version":"1","instructions":"Classify.",
                  "outputSchema":{"type":"object","properties":{"category":{"type":"string"},"summary":{"type":"string"}},"required":["category","summary"]},
                  "route":{"fallback":["test:streamer"]}}}""";
        assertThat(call("POST", "/api/v1/agents", ADMIN, def).statusCode()).isEqualTo(200);
        var res = call("POST", "/api/v1/agents/streamer/invoke/stream", ADMIN, "{\"prompt\":\"Classify\"}");
        assertThat(res.statusCode()).isEqualTo(200);
        List<Sse> events = parseSse(res.body());
        assertThat(events).extracting(Sse::name).contains("text").last().isEqualTo("result");
        assertThat(events.stream().filter(e -> e.name().equals("text")).count()).isGreaterThan(1);
        assertThat(res.body()).doesNotContain(SECRET);
        JsonNode result = events.get(events.size() - 1).data();
        assertThat(result.path("valid").asBoolean()).isTrue();
        assertThat(result.at("/output/category").asString()).isEqualTo("refund");
        assertThat(result.path("requestId").asString()).isNotBlank();

        var missing = parseSse(call("POST", "/api/v1/agents/nope/invoke/stream", ADMIN, "{\"prompt\":\"x\"}").body());
        assertThat(missing).extracting(Sse::name).containsExactly("error");
        assertThat(call("POST", "/api/v1/agents/streamer/invoke/stream", key("VIEWER"), "{\"prompt\":\"x\"}").statusCode()).isEqualTo(403);
    }

    /** Reports the thread a request runs on (test only). */
    @org.springframework.web.bind.annotation.RestController
    static class ThreadProbe {
        @org.springframework.web.bind.annotation.GetMapping("/api/v1/test-thread")
        public java.util.Map<String, Object> thread() {
            return java.util.Map.of("virtual", Thread.currentThread().isVirtual());
        }
    }

    @Test
    void webRequestsRunOnVirtualThreadsWithABoundedDatabasePool(@Autowired javax.sql.DataSource ds) throws Exception {
        assertThat(Json.parse(call("GET", "/api/v1/test-thread", ADMIN, null).body()).path("virtual").asBoolean()).isTrue();
        assertThat(((com.zaxxer.hikari.HikariDataSource) ds).getMaximumPoolSize()).isEqualTo(10);
    }

    @Test
    void llmRateLimitsFromConfigurationApplyToEveryCallAndFallBack() throws Exception {
        catalog.register(ScriptedModel.of("limited:small", r -> "{\"category\":\"other\",\"summary\":\"limited\"}"));
        catalog.register(ScriptedModel.of("test:spare", r -> "{\"category\":\"other\",\"summary\":\"spare\"}"));
        String def = """
                {"kind":"api","api":{"name":"limited","version":"1","instructions":"Classify.",
                  "outputSchema":{"type":"object","properties":{"category":{"type":"string"},"summary":{"type":"string"}},"required":["category","summary"]},
                  "route":{"fallback":["limited:small","test:spare"]}}}""";
        assertThat(call("POST", "/api/v1/agents", ADMIN, def).statusCode()).isEqualTo(200);
        List<String> served = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            served.add(Json.parse(call("POST", "/api/v1/agents/limited/invoke", ADMIN, "{\"prompt\":\"x\"}").body()).path("model").asString());
        }
        // Two requests a minute for the "limited" provider: the third call falls back to the next model in the route.
        assertThat(served).containsExactly("limited:small", "limited:small", "test:spare");
    }
}
