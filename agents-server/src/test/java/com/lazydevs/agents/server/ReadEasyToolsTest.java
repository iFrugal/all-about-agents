package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import tools.jackson.databind.JsonNode;

/** The shipped example files, end to end: an agent looks up rows in another database through a Read-Easy query. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:readeasyserver;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "spring.config.import=file:../read-easy.example.yaml",
        "agents.read-easy.connections.shop.url=jdbc:h2:mem:shop;DB_CLOSE_DELAY=-1",
        "agents.read-easy.connections.shop.username=sa",
        "agents.read-easy.connections.shop.password-env=",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class ReadEasyToolsTest {

    static final String ADMIN = "test-admin-token-123456";
    static Path home;

    @BeforeAll
    static void shop() throws Exception {
        home = Files.createTempDirectory("agents-read-easy");
        Files.copy(Path.of("../read-easy-orders.example.yaml"), home.resolve("orders.yaml"));
        try (var c = DriverManager.getConnection("jdbc:h2:mem:shop;DB_CLOSE_DELAY=-1", "sa", ""); var s = c.createStatement()) {
            s.execute("CREATE TABLE orders (id INT, tenant_id VARCHAR(20), customer VARCHAR(50), total NUMERIC(10,2), placed_on DATE)");
            s.execute("INSERT INTO orders VALUES (1, 'default', 'Ann Lee', 10.50, '2026-01-10'), (2, 'other', 'Ann Lee', 99, '2026-01-11')");
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "readeasy");
        r.add("agents.workspace", () -> home.toString());
        r.add("agents.home", () -> home.toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    @Autowired TraceStore traces;
    final HttpClient http = HttpClient.newHttpClient();

    HttpResponse<String> call(String method, String path, String token, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json");
        if (token != null) b.header("Authorization", "Bearer " + token);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    static String agent(String name, String tools, String httpTools) {
        return "{\"kind\":\"agentic\",\"agent\":{\"name\":\"" + name + "\",\"version\":\"1\",\"route\":{\"fallback\":[\"test:orders\"]},\"tools\":" + tools
                + ",\"maxSteps\":4},\"tools\":" + httpTools + "}";
    }

    @Test
    void anAgentLooksUpRowsThroughAConfiguredQuery() throws Exception {
        var step = new AtomicInteger();
        catalog.register(new ScriptedModel("test:orders", r -> step.incrementAndGet() == 1
                ? new ModelReply(null, List.of(new RequestedCall("c1", "search_orders", Json.parse("{\"customer\":\"Ann\"}"))), new Usage(50, 5, 0), "m", null)
                : new ModelReply("Ann has one order.", List.of(), new Usage(70, 8, 0), "m", null)));

        var tools = Json.parse(call("GET", "/api/v1/platform-tools", ADMIN, null).body());
        assertThat(tools).hasSize(1);
        assertThat(tools.at("/0/name").asString()).isEqualTo("search_orders");
        assertThat(tools.at("/0/args/properties/orderBy/enum/0").asString()).isEqualTo("placed_on DESC");

        assertThat(call("POST", "/api/v1/agents", ADMIN, agent("orders", "[\"search_orders\"]", "[]")).statusCode()).isEqualTo(200);
        assertThat(call("POST", "/api/v1/agents", ADMIN, agent("typo", "[\"serch_orders\"]", "[]")).statusCode()).isEqualTo(400);
        assertThat(call("POST", "/api/v1/agents", ADMIN, agent("clash", "[\"search_orders\"]",
                "[{\"name\":\"search_orders\",\"url\":\"https://api.example.com/x\",\"allowedHosts\":[\"api.example.com\"]}]")).body()).contains("taken by a platform tool");

        String id = Json.parse(call("POST", "/api/v1/agents/orders/runs", ADMIN, "{\"task\":\"How many orders does Ann have?\"}").body()).path("runId").asString();
        JsonNode state = null;
        for (int i = 0; i < 50; i++) {
            state = Json.parse(call("GET", "/api/v1/agent-runs/" + id, ADMIN, null).body());
            if (!"running".equals(state.path("status").asString())) break;
            Thread.sleep(100);
        }
        assertThat(state.path("status").asString()).isEqualTo("ok");
        var calls = traces.find("default", state.path("traceId").asString()).orElseThrow().toolCalls();
        assertThat(calls).singleElement().satisfies(c -> {
            assertThat(c.name()).isEqualTo("search_orders");
            // The other tenant's row is not there.
            assertThat(c.result().path("rowCount").asInt()).isEqualTo(1);
            assertThat(c.result().at("/rows/0/ID").asInt()).isEqualTo(1);
        });
    }

    @Test
    void readEasysOwnEndpointsAreNotExposed() throws Exception {
        for (String token : new String[] {null, ADMIN}) {
            assertThat(call("POST", "/read/list?queryId=orders.search", token, "{\"customer\":\"Ann\"}").statusCode()).isIn(404, 405);
        }
        assertThat(call("GET", "/api/v1/platform-tools", null, null).statusCode()).isEqualTo(401);
    }

    @Test
    void anotherTenantIsNotOfferedTheTool() throws Exception {
        var created = call("POST", "/api/v1/keys", ADMIN, "{\"name\":\"o\",\"role\":\"EDITOR\",\"tenant\":\"other\"}");
        String key = Json.parse(created.body()).path("key").asString();
        assertThat(Json.parse(call("GET", "/api/v1/platform-tools", key, null).body())).isEmpty();
        assertThat(call("POST", "/api/v1/agents", key, agent("orders", "[\"search_orders\"]", "[]")).statusCode()).isEqualTo(400);
    }
}
