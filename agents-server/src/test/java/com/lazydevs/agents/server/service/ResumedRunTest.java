package com.lazydevs.agents.server.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.store.EvalRunStore;
import com.lazydevs.agents.eval.config.TargetSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.target.Target;
import com.lazydevs.agents.eval.target.TargetContext;
import com.lazydevs.agents.eval.target.TargetFactory;
import com.lazydevs.agents.eval.target.TargetFailure;
import com.lazydevs.agents.eval.target.TargetResponse;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import com.lazydevs.agents.server.TestApi;
import com.lazydevs.agents.server.TestDb;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import tools.jackson.databind.JsonNode;

/**
 * What a run looks like after a server was stopped in the middle of it and another one resumed it: every case, token and
 * run counts once, and the second part follows the same limits as the first.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:resumed;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=" + TestApi.ADMIN,
        "agents.llm.limits.eval-max-wait=PT7M",
        "agents.canary.tick-ms=3600000"})
class ResumedRunTest {

    static final AtomicInteger TENANTS = new AtomicInteger();
    static final Map<String, AtomicInteger> attempts = new ConcurrentHashMap<>();
    /** The tenant and the longest wait that each call saw. */
    static final Set<String> limits = ConcurrentHashMap.newKeySet();
    static Path ws;

    /** c1 passes and c2 fails, c3 errors at first, and c4 waits for a rate limit until its server is stopped. */
    static String answer(String id, Runnable fails) {
        int attempt = attempts.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
        RateLimitWait wait = RateLimitWait.current();
        limits.add(LlmCallContext.tenant() + " " + wait.max(null));
        if (id.equals("c1")) {
            wait.started();
            sleep(60);
            wait.ended();
        }
        if (id.equals("c3") && attempt == 1) fails.run();
        if (id.equals("c4") && attempt == 1) {
            for (int i = 0; i < 1000 && !wait.stopped(); i++) sleep(20);
            fails.run();
        }
        return id.equals("c2") ? "bad" : "good";
    }

    static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            throw new IllegalStateException(e);
        }
    }

    @TestConfiguration
    static class Setup {
        /** An agent of the user's own: the platform sees its tokens only in the responses. */
        @Bean TargetFactory external() {
            return new TargetFactory() {
                @Override public String type() { return "external"; }

                @Override public Target create(TargetSpec spec, TargetContext ctx) {
                    return new Target() {
                        @Override public String version() { return "external@1"; }

                        @Override public TargetResponse invoke(EvalCase c, int trial) {
                            String text = answer(c.id(), () -> { throw new TargetFailure("rate limited", null, new Usage(100, 0, 0.5), List.of()); });
                            Usage u = c.id().equals("c2") ? Usage.unpriced(10, 2) : new Usage(10, 2, 0.25);
                            return new TargetResponse(Json.text(text), List.of(), null, ModelInfo.UNKNOWN, u, List.of(), List.of());
                        }
                    };
                }
            };
        }

        @Bean @Primary JudgeGateway judge() {
            return r -> { throw new IllegalStateException("the judge is down"); };
        }
    }

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-resumed");
        Files.createDirectories(ws.resolve("datasets"));
        var cases = new StringBuilder();
        for (int i = 1; i <= 5; i++) cases.append("{\"id\":\"c").append(i).append("\",\"input\":\"case c").append(i).append("\",\"expectations\":{\"says\":[\"good\"],\"tone\":{}}}\n");
        Files.writeString(ws.resolve("datasets/five.jsonl"), cases);
        for (String target : List.of("external", "agent")) {
            Files.writeString(ws.resolve(target + ".yaml"), """
                    name: %s
                    dataset: datasets/five.jsonl
                    concurrency: 5
                    target: {type: %s, retries: 0, timeoutSeconds: 60, options: {agent: echo}}
                    judge: {provider: test, model: j1}
                    scorers:
                      - {name: says, type: contains}
                      - {name: tone, type: llm_judge, config: {rubric: "Is it kind?"}}
                    """.formatted(target, target));
        }
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "resumed");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired EvalRunStore store;
    @Autowired EvalService eval;
    @Autowired Workspace workspace;
    @Autowired PlatformAudit audit;
    @Autowired ModelCatalog catalog;

    final List<EvalRuns> servers = new ArrayList<>();
    String tenant;
    TestApi api;

    @BeforeEach
    void setUp() throws Exception {
        attempts.clear();
        limits.clear();
        tenant = "resumed" + TENANTS.incrementAndGet();
        api = TestApi.tenant(port, tenant);
    }

    @AfterEach
    void stopServers() {
        servers.forEach(EvalRuns::stop);
    }

    /** A database that is slow to look a run up and to end it, so whatever must not overtake those calls gets its chance to. */
    static EvalRunStore slow(EvalRunStore store) {
        return (EvalRunStore) java.lang.reflect.Proxy.newProxyInstance(EvalRunStore.class.getClassLoader(), new Class<?>[] {EvalRunStore.class}, (proxy, m, args) -> {
            if (m.getName().equals("find") || m.getName().equals("finish")) sleep(200);
            try {
                return m.invoke(store, args);
            } catch (java.lang.reflect.InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }

    EvalRuns server() {
        var s = new EvalRuns(slow(store), eval, workspace, audit, Duration.ofMinutes(5), Duration.ofMillis(100));
        servers.add(s);
        return s;
    }

    JsonNode await(String id, Predicate<JsonNode> until) throws Exception {
        JsonNode r = null;
        for (int i = 0; i < 600; i++) {
            r = api.get("/runs/" + id);
            if (until.test(r)) return r;
            Thread.sleep(50);
        }
        throw new AssertionError("gave up waiting: " + r);
    }

    /** Stops the first server while c4 waits, and lets another finish the run. */
    JsonNode stopAndResume(String config) throws Exception {
        var first = server();
        String id = first.start(tenant, "alice", config).run().id();
        JsonNode running = await(id, r -> r.path("done").asInt() == 4);
        assertThat(running.path("status").asString()).isEqualTo("running");
        assertThat(running.path("config").asString()).isEqualTo(config);
        assertThat(running.path("total").asInt()).isEqualTo(5);
        assertThat(running.path("resumable").asBoolean()).isFalse();
        for (String f : List.of("experimentId", "passRate", "scorerErrors", "error")) assertThat(running.get(f).isNull()).as(f).isTrue();

        first.stop();
        JsonNode cut = api.get("/runs/" + id);
        assertThat(cut.path("status").asString()).isEqualTo("failed");
        assertThat(cut.path("error").asString()).contains("server stopped");
        assertThat(cut.path("resumable").asBoolean()).as("at once, without waiting for the heartbeat to go stale").isTrue();
        assertThat(api.get("/usage").at("/days/0/runs").asInt()).isZero();

        assertThat(server().resume(tenant, "bob", id).run().done()).as("the errored case is to do again").isEqualTo(3);
        JsonNode done = await(id, r -> !r.path("status").asString().equals("running"));
        assertThat(done.path("status").asString()).as(done.toString()).isEqualTo("done");
        assertThat(done.path("startedAt").asString()).isEqualTo(running.path("startedAt").asString());
        assertThat(done.path("done").asInt()).isEqualTo(5);
        assertThat(done.path("passRate").asDouble()).isEqualTo(0.8);
        assertThat(done.path("scorerErrors").asInt()).as("the judge failed before and after the stop").isEqualTo(5);

        Map<String, Integer> asked = new java.util.TreeMap<>();
        attempts.forEach((k, v) -> asked.put(k, v.get()));
        assertThat(asked).isEqualTo(Map.of("c1", 1, "c2", 1, "c3", 2, "c4", 2, "c5", 1));
        assertThat(limits).as("tenant and wait, before and after").containsExactly(tenant + " PT7M");

        // The execution that was stopped has woken up by now, and wrote nothing.
        assertThat(api.get("/experiments")).hasSize(1);
        JsonNode exp = api.get("/experiments/" + done.path("experimentId").asString());
        assertThat(exp.at("/summary/passed").asInt()).isEqualTo(4);
        assertThat(exp.at("/summary/failed").asInt()).isEqualTo(1);
        assertThat(exp.at("/summary/errors").asInt()).isZero();
        assertThat(exp.at("/summary/scorerErrors/tone/errors").asInt()).isEqualTo(5);
        JsonNode results = api.get("/experiments/" + done.path("experimentId").asString() + "/results");
        assertThat(results.valueStream().map(r -> r.path("caseId").asString()).toList()).containsExactly("c1", "c2", "c3", "c4", "c5");
        assertThat(results.get(0).at("/trace/waitedMs").asLong()).as("waited before the stop").isBetween(50L, 5000L);

        JsonNode day = api.get("/usage").at("/days/0");
        assertThat(day.path("runs").asInt()).isEqualTo(1);
        assertThat(day.path("caseRuns").asInt()).isEqualTo(5);
        assertThat(day.path("agentCalls").asInt()).isZero();
        return exp;
    }

    @Test
    void aResumedRunOfAnExternalAgentCountsEverythingOnce() throws Exception {
        JsonNode exp = stopAndResume("external.yaml");
        JsonNode day = api.get("/usage").at("/days/0");
        // Five answers of 10 tokens, and the attempt at c3 that failed before the stop.
        assertThat(day.path("inputTokens").asInt()).isEqualTo(150);
        assertThat(day.path("costUsd").asDouble()).isEqualTo(4 * 0.25 + 0.5);
        assertThat(day.path("costUnknown").asBoolean()).isTrue();
        assertThat(exp.at("/summary/totalCostUsd").asDouble()).isEqualTo(4 * 0.25 + 0.5);
        assertThat(exp.at("/summary/costUnknown").asBoolean()).as("c2, from before the stop, has no price").isTrue();
    }

    @Test
    void aResumedRunOfAPlatformAgentCountsEverythingOnce() throws Exception {
        catalog.register(new ScriptedModel("resumed:m", req -> {
            String id = req.messages().getLast().content().replaceAll("(?s).*(c\\d).*", "$1");
            try {
                String text = answer(id, () -> { throw new IllegalStateException("filtered"); });
                return new ModelReply(text, List.of(), new Usage(10, 2, 0.25), "m", null);
            } catch (IllegalStateException e) {
                throw new ModelException(ModelException.Kind.CONTENT_FILTERED, e.getMessage());
            }
        }));
        api.ok("POST", "/agents", "{\"kind\":\"api\",\"api\":{\"name\":\"echo\",\"version\":\"1\",\"instructions\":\"Answer.\",\"route\":{\"fallback\":[\"resumed:m\"]}}}");
        JsonNode exp = stopAndResume("agent.yaml");
        JsonNode day = api.get("/usage").at("/days/0");
        assertThat(day.path("inputTokens").asInt()).isEqualTo(50);
        assertThat(day.path("costUsd").asDouble()).isEqualTo(5 * 0.25);
        assertThat(exp.at("/summary/totalCostUsd").asDouble()).isEqualTo(5 * 0.25);
    }

    @Test
    void anExecutionThatLostItsRunStopsWaiting() throws Exception {
        var first = server();
        String id = first.start(tenant, "alice", "external.yaml").run().id();
        await(id, r -> r.path("done").asInt() == 4);
        // Another server takes it over, as after a long pause of the first one. The next heartbeat finds out.
        var now = java.time.Instant.now();
        assertThat(store.claim(tenant, id, "other", java.sql.Timestamp.from(now.plusSeconds(60)), java.sql.Timestamp.from(now))).isTrue();
        for (int i = 0; i < 100 && first.running() > 0; i++) sleep(50);
        assertThat(first.running()).isZero();
        assertThat(store.find(tenant, id).orElseThrow().owner()).isEqualTo("other");
        assertThat(api.get("/experiments").isEmpty()).isTrue();
        assertThat(api.get("/usage").at("/days/0/runs").asInt()).isZero();
    }
}
