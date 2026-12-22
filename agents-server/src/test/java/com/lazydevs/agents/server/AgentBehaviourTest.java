package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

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
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import tools.jackson.databind.JsonNode;

/** How agents behave for the people who set them up and call them, over HTTP. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:behaviour;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=" + TestApi.ADMIN,
        "agents.approvals.timeout=PT2S",
        "agents.approvals.poll=PT0.1S",
        "agents.canary.tick-ms=3600000"})
class AgentBehaviourTest {

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-behaviour");
        Files.createDirectories(ws.resolve("datasets"));
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "behaviour");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;

    static ModelReply reply(String text) {
        return new ModelReply(text, List.of(), new Usage(10, 2, 0), "m", null);
    }

    static ModelReply calls(String tool, String args) {
        return new ModelReply(null, List.of(new RequestedCall("c1", tool, Json.parse(args))), new Usage(10, 2, 0), "m", null);
    }

    /** The result of the last tool call, or null when the model has not called one yet. */
    static String toolResult(List<ChatMessage> messages) {
        var last = messages.get(messages.size() - 1);
        return ChatMessage.TOOL.equals(last.role()) ? last.content() : null;
    }

    @Test
    void anAgentSavedWithANullSchemaAcceptsPlainText() throws Exception {
        catalog.register(new ScriptedModel("test:plain", r -> {
            assertThat(r.messages().get(0).content()).doesNotContain("JSON Schema");
            return reply("Plain words, not JSON.");
        }));
        var api = TestApi.tenant(port, "plain");
        // The UI sends null for a schema that was left empty.
        api.ok("POST", "/agents", """
                {"kind":"api","api":{"name":"plain","version":"1","outputSchema":null,"route":{"fallback":["test:plain"]}}}""");
        var res = api.call("POST", "/agents/plain/invoke", "{\"prompt\":\"hello\"}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        JsonNode body = Json.parse(res.body());
        assertThat(body.path("valid").asBoolean()).isTrue();
        assertThat(body.path("output").isString()).isTrue();
        assertThat(body.path("output").asString()).isEqualTo("Plain words, not JSON.");
        assertThat(api.ok("POST", "/mcp", "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"tools/list\"}").at("/result/tools/0").has("outputSchema")).isFalse();
    }

    @Test
    void aToolSavedWithNullArgumentsCanBeCalled() throws Exception {
        catalog.register(new ScriptedModel("test:null-args", r -> toolResult(r.messages()) == null
                ? calls("status", "{}") : reply("Tool said: " + toolResult(r.messages()))));
        var api = TestApi.tenant(port, "nullargs");
        api.ok("POST", "/agents", """
                {"kind":"agentic","agent":{"name":"checker","version":"1","route":{"fallback":["test:null-args"]},"tools":["status"]},
                 "tools":[{"name":"status","args":null,"url":"https://status.example.invalid/now","allowedHosts":["status.example.invalid"]}]}""");
        // The host does not exist, so the call fails, but the guard must let it through.
        assertThat(api.agentRun("checker", "{\"task\":\"Is it up?\"}").path("answer").asString()).startsWith("Tool said: Tool error");
    }
}
