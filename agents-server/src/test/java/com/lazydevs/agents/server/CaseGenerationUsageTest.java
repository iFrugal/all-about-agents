package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.eval.json.Json;
import com.sun.net.httpserver.HttpServer;

import tools.jackson.databind.JsonNode;

/** Suggesting cases calls a model like everything else: counted once, limited, patient with a 429, and without leaking data. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:generation;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=" + TestApi.ADMIN,
        "agents.limits.case-runs-per-day=3",
        "agents.canary.tick-ms=3600000"})
class CaseGenerationUsageTest {

    static Path ws;
    static HttpServer provider;
    static final AtomicInteger refused = new AtomicInteger();
    static final List<String> prompts = new CopyOnWriteArrayList<>();

    /** The model "priced" refuses its first request with a 429, "down" is broken. */
    @BeforeAll
    static void start() throws Exception {
        ws = Files.createTempDirectory("agents-generation");
        Files.createDirectories(ws.resolve("datasets"));
        Files.writeString(ws.resolve("datasets/mail.jsonl"), "{\"id\":\"m1\",\"input\":\"I am jo@example.com, my key is " + TestApi.SECRET
                + "\",\"expectations\":{\"says\":[\"key\"]}}\n");
        Files.writeString(ws.resolve("mail.yaml"), """
                name: mail
                dataset: datasets/mail.jsonl
                target: {type: no-such-target}
                scorers: [{name: says, type: contains}]
                """);
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/v1/chat/completions", x -> {
            JsonNode req = Json.parse(new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            String model = req.path("model").asString();
            int status = "down".equals(model) ? 500 : "priced".equals(model) && refused.getAndIncrement() == 0 ? 429 : 200;
            String body = "{\"error\":{\"message\":\"not now\"}}";
            if (status == 200) {
                prompts.add(req.path("messages").toString());
                String text = "{\"cases\":[{\"id\":\"g" + prompts.size() + "\",\"input\":\"Call ann@example.com with " + TestApi.SECRET
                        + "\",\"expectations\":{\"says\":[\"call\"]}}]}";
                body = """
                        {"id":"c1","object":"chat.completion","created":1,"model":"%s","choices":[{"index":0,"finish_reason":"stop",
                         "message":{"role":"assistant","content":%s}}],"usage":{"prompt_tokens":1000,"completion_tokens":500,"total_tokens":1500}}"""
                        .formatted(model, Json.write(Json.text(text)));
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().add("Content-Type", "application/json");
            if (status == 429) x.getResponseHeaders().add("Retry-After", "1");
            x.sendResponseHeaders(status, bytes.length);
            x.getResponseBody().write(bytes);
            x.close();
        });
        provider.start();
    }

    @AfterAll
    static void stop() {
        provider.stop(0);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "generation");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
        // The provider is the local stand-in above, so any variable that is set will do as its key.
        r.add("agents.providers[0].name", () -> "local");
        r.add("agents.providers[0].type", () -> "openai-compatible");
        r.add("agents.providers[0].endpoint", () -> "http://127.0.0.1:" + provider.getAddress().getPort() + "/v1");
        r.add("agents.providers[0].apiKeyEnv", () -> "PATH");
        r.add("agents.providers[0].prices[0].model", () -> "priced");
        r.add("agents.providers[0].prices[0].inputPerMillion", () -> "11");
        r.add("agents.providers[0].prices[0].outputPerMillion", () -> "22");
    }

    @LocalServerPort int port;

    static String ask(String model) {
        return "{\"dataset\":\"datasets/mail.jsonl\",\"count\":1,\"guidance\":\"Like the one from bob@example.com\","
                + "\"generator\":{\"provider\":\"local\",\"model\":\"" + model + "\"}}";
    }

    @Test
    void aSuggestionIsCountedLimitedRedactedAndKeptOutOfEvals() throws Exception {
        TestApi api = TestApi.tenant(port, "generation");
        JsonNode made = api.ok("POST", "/dataset-suggestions", ask("priced"));
        assertThat(refused.get()).as("a 429 was waited for").isEqualTo(2);

        // Neither the model nor the store sees the secrets and personal data of the dataset, the guidance or the reply.
        String seen = prompts.get(0) + made;
        assertThat(seen).contains("[EMAIL]").doesNotContain("@example.com").doesNotContain(TestApi.SECRET);

        JsonNode day = api.get("/usage").at("/days/0");
        assertThat(day.path("agentCalls").asInt()).isEqualTo(1);
        assertThat(day.path("inputTokens").asInt()).isEqualTo(1000);
        assertThat(day.path("outputTokens").asInt()).isEqualTo(500);
        assertThat(day.path("costUsd").asDouble()).isCloseTo(0.022, within(1e-9));
        assertThat(day.path("costUnknown").asBoolean(true)).isFalse();

        // An eval sees the suggestion only after a person approved it, and an edit is redacted as well.
        assertThat(api.ok("POST", "/runs", "{\"config\":\"mail.yaml\"}").path("total").asInt()).isEqualTo(1);
        String id = made.at("/suggestions/0/id").asString();
        api.ok("POST", "/dataset-suggestions/" + id + "/approve",
                "{\"proposedCase\":{\"id\":\"e1\",\"input\":\"Ask kim@example.com\",\"expectations\":{\"says\":[\"ask\"]}}}");
        assertThat(api.ok("POST", "/runs", "{\"config\":\"mail.yaml\"}").path("total").asInt()).isEqualTo(2);
        assertThat(Files.readString(ws.resolve("datasets/mail.jsonl"))).contains("Ask [EMAIL]").doesNotContain("kim@example.com");

        // Without a price the cost is unknown, not 0.
        api.ok("POST", "/dataset-suggestions", ask("unpriced"));
        day = api.get("/usage").at("/days/0");
        assertThat(day.path("agentCalls").asInt()).isEqualTo(2);
        assertThat(day.path("costUnknown").asBoolean()).isTrue();

        // The daily limit holds before the model is asked.
        api.ok("POST", "/dataset-suggestions", ask("unpriced"));
        int asked = prompts.size();
        assertThat(api.call("POST", "/dataset-suggestions", ask("unpriced")).statusCode()).isEqualTo(429);
        assertThat(prompts).hasSize(asked);
    }

    @Test
    void aGeneratorThatFailsIsNamedAsTheProblem() throws Exception {
        TestApi api = TestApi.tenant(port, "generator-down");
        var r = api.call("POST", "/dataset-suggestions", ask("down"));
        assertThat(r.statusCode()).as(r.body()).isEqualTo(502);
        assertThat(r.body()).contains("local:down");
    }
}
