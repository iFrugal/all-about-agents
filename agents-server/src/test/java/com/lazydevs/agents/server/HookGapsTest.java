package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.api.ApiAgent;
import com.lazydevs.agents.runtime.api.ApiAgentHook;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import com.lazydevs.agents.server.harness.AgentRuntime;
import tools.jackson.databind.JsonNode;

/**
 * Gaps found porting real agents: JSON mode, telling a refused hook call from an outage, the hook call ceiling,
 * per-call settings for hook calls, and recovering a reply that is not valid JSON.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:hookgaps;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class HookGapsTest {

    static final List<String> told = new CopyOnWriteArrayList<>();

    @TestConfiguration
    static class Hooks {
        /** Asks a second model, with its own settings, and says what went wrong when it cannot. */
        @Bean
        ApiAgentHook careful() {
            return new ApiAgentHook() {
                @Override public String name() { return "careful"; }

                @Override
                public JsonNode after(Context ctx, JsonNode output) {
                    String model = ctx.request().prompt();
                    try {
                        var r = ctx.models().call(List.of(ChatMessage.user("Reply in JSON: check")), null,
                                new CallOptions(77, 0.0, null, Duration.ofMillis(300), List.of(model), true));
                        told.add("ok " + r.text());
                    } catch (ModelCallFailed e) {
                        told.add(e.failure().value() + (e.contentFiltered() ? " filtered" : ""));
                    }
                    return output;
                }
            };
        }

        /** Closes a reply the model cut short. */
        @Bean
        ApiAgentHook closer() {
            return new ApiAgentHook() {
                @Override public String name() { return "closer"; }

                @Override
                public JsonNode recover(Context ctx, String text, JsonNode parsed, List<String> errors) {
                    return parsed == null && text.strip().startsWith("{") ? Json.parse(text.strip() + "}") : null;
                }
            };
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "hookgaps");
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    @Autowired AgentRuntime runtime;
    final HttpClient http = HttpClient.newHttpClient();
    static final String SCHEMA = "{\"type\":\"object\",\"properties\":{\"label\":{\"type\":\"string\"}},\"required\":[\"label\"]}";

    HttpResponse<String> call(String method, String path, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer test-admin-token-123456");
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    HttpResponse<String> save(String name, String model, String extra) throws Exception {
        return call("POST", "/api/v1/agents", """
                {"kind":"api","api":{"name":"%s","version":"1","instructions":"Label the message.","outputSchema":%s,
                  "route":{"fallback":["%s"]}, "maxRepairs":0 %s}}""".formatted(name, SCHEMA, model, extra));
    }

    @Test
    void jsonModeIsOnByDefaultWhenThereIsASchema() throws Exception {
        List<ModelRequest> seen = new CopyOnWriteArrayList<>();
        catalog.register(ScriptedModel.of("hg:json", r -> { seen.add(r); return "{\"label\":\"x\"}"; }));
        assertThat(save("j-auto", "hg:json", "").statusCode()).isEqualTo(200);
        assertThat(save("j-off", "hg:json", ",\"jsonMode\":false").statusCode()).isEqualTo(200);
        assertThat(save("j-native", "hg:json", ",\"structuredOutput\":true").statusCode()).isEqualTo(200);
        assertThat(save("j-raw", "hg:json", ",\"promptMode\":\"raw\"").statusCode()).isEqualTo(200);
        for (String a : List.of("j-auto", "j-off", "j-native", "j-raw")) {
            assertThat(call("POST", "/api/v1/agents/" + a + "/invoke", "{\"prompt\":\"x\"}").statusCode()).as(a).isEqualTo(200);
        }
        assertThat(seen).extracting(ModelRequest::jsonMode).containsExactly(true, false, false, false);
        assertThat(seen.get(2).outputSchema()).isNotNull();

        var both = save("j-both", "hg:json", ",\"structuredOutput\":true,\"jsonMode\":true");
        assertThat(both.statusCode()).isEqualTo(400);
        assertThat(both.body()).contains("not both");
        var raw = call("POST", "/api/v1/agents", """
                {"kind":"api","api":{"name":"j-raw-on","version":"1","instructions":"Label it.","route":{"fallback":["hg:json"]},
                  "promptMode":"raw","jsonMode":true}}""");
        assertThat(raw.statusCode()).isEqualTo(400);
        assertThat(raw.body()).contains("word JSON");
    }

    @Test
    void aHookTellsARefusedCallFromAnOutageAndSetsItsOwnOptions() throws Exception {
        List<ModelRequest> seen = new CopyOnWriteArrayList<>();
        catalog.register(ScriptedModel.of("hg:main", r -> "{\"label\":\"x\"}"));
        catalog.register(ScriptedModel.of("hg:second", r -> { seen.add(r); return "{\"ok\":true}"; }));
        catalog.register(new ScriptedModel("hg:filtered", r -> { throw new ModelException(ModelException.Kind.CONTENT_FILTERED, "simulated filter"); }));
        catalog.register(new ScriptedModel("hg:down", r -> { throw new ModelException(ModelException.Kind.UNAVAILABLE, "simulated outage"); }));
        catalog.register(new ScriptedModel("hg:slow", r -> {
            try { Thread.sleep(3000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return new ModelReply("late", List.of(), new Usage(1, 1, 0.0), "m", null);
        }));
        assertThat(save("careful", "hg:main", ",\"hooks\":[\"careful\"]").statusCode()).isEqualTo(200);
        told.clear();
        for (String m : List.of("hg:second", "hg:filtered", "hg:down", "hg:slow")) {
            var res = call("POST", "/api/v1/agents/careful/invoke", "{\"prompt\":\"" + m + "\"}");
            assertThat(res.statusCode()).as(m + ": " + res.body()).isEqualTo(200);
        }
        assertThat(told).containsExactly("ok {\"ok\":true}", "rejected filtered", "unavailable", "unavailable");
        assertThat(seen.get(0).maxTokens()).isEqualTo(77);
        assertThat(seen.get(0).temperature()).isEqualTo(0.0);
        assertThat(seen.get(0).jsonMode()).isTrue();
    }

    @Test
    void aHookCallWithATimeoutKeepsTheTenantAndTheWaitOfItsCaller() throws Exception {
        var waits = new CopyOnWriteArrayList<String>();
        catalog.register(ScriptedModel.of("hg:waits", r -> {
            waits.add(LlmCallContext.tenant() + " " + RateLimitWait.current().max(null));
            return "{\"label\":\"x\"}";
        }));
        assertThat(save("waiting", "hg:waits", ",\"hooks\":[\"careful\"]").statusCode()).isEqualTo(200);
        // An eval lets its calls wait longer for a rate limit than a product does, and leaves that wait out of the latency.
        RateLimitWait.upTo(Duration.ofMinutes(7)).call(() -> runtime.invokeNow("default", "waiting", null,
                new ApiAgent.Request(null, null, "hg:waits", null, null)));
        assertThat(waits).containsExactly("default PT7M", "default PT7M");
    }

    @Test
    void theHookCallCeilingIsSetByTheServer() throws Exception {
        catalog.register(ScriptedModel.of("hg:c", r -> "{\"label\":\"x\"}"));
        assertThat(save("fifteen", "hg:c", ",\"hooks\":[\"careful\"],\"maxHookCalls\":15").statusCode()).isEqualTo(200);
        var tooMany = save("too-many", "hg:c", ",\"hooks\":[\"careful\"],\"maxHookCalls\":21");
        assertThat(tooMany.statusCode()).isEqualTo(400);
        assertThat(tooMany.body()).contains("at most 20").contains("agents.api.max-hook-calls");
    }

    @Test
    void aHookCanRecoverAReplyThatIsNotValidJson() throws Exception {
        List<ModelRequest> seen = new CopyOnWriteArrayList<>();
        catalog.register(ScriptedModel.of("hg:cut", r -> { seen.add(r); return "{\"label\":\"refund\""; }));
        assertThat(save("closed", "hg:cut", ",\"hooks\":[\"closer\"]").statusCode()).isEqualTo(200);
        var res = call("POST", "/api/v1/agents/closed/invoke", "{\"prompt\":\"x\"}");
        assertThat(res.statusCode()).as(res.body()).isEqualTo(200);
        assertThat(Json.parse(res.body()).at("/output/label").asString()).isEqualTo("refund");
        assertThat(seen).hasSize(1);

        // Without the hook the same reply fails as invalid output.
        assertThat(save("open", "hg:cut", "").statusCode()).isEqualTo(200);
        var bad = call("POST", "/api/v1/agents/open/invoke", "{\"prompt\":\"x\"}");
        assertThat(bad.statusCode()).isEqualTo(422);
        assertThat(Json.parse(bad.body()).path("failure").asString()).isEqualTo("invalid_output");
    }
}
