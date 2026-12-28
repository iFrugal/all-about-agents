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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.core.env.Environment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.store.ScheduleStore;
import com.lazydevs.agents.demo.DemoKit;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.server.canary.CanaryService;

/**
 * Two servers on one database tick the same due canary at the same moment: it runs once. On Postgres
 * (AGENTS_TEST_PG_URL) both servers share one schema; on H2 they share one in-memory database.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:canarylock;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=test-admin-token-123456",
        "agents.canary.tick-ms=3600000"})
class CanaryLockTest {

    static Path ws;
    static ConfigurableApplicationContext second;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-canary-lock");
        DemoKit.write(ws);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "canarylock");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @AfterAll
    static void stopSecond() {
        if (second != null) second.close();
    }

    @LocalServerPort int port;
    @Autowired CanaryService first;
    @Autowired ScheduleStore schedules;
    @Autowired Environment env;
    final HttpClient http = HttpClient.newHttpClient();
    static final String ADMIN = "test-admin-token-123456";

    HttpResponse<String> call(String method, String path, String body) throws Exception {
        var b = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + ADMIN);
        b.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
        return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
    }

    /** A second server: same database, same workspace, its own scheduler. */
    CanaryService startSecond() {
        List<String> args = new ArrayList<>();
        for (String k : List.of("spring.datasource.url", "spring.datasource.username", "spring.datasource.password", "spring.flyway.schemas",
                "agents.workspace", "agents.home", "agents.api.token", "agents.canary.tick-ms")) {
            String v = env.getProperty(k);
            if (v != null) args.add("--" + k + "=" + v);
        }
        args.add("--server.port=0");
        args.add("--agents.ui.enabled=false");
        second = new SpringApplicationBuilder(AllAboutAgentsApplication.class).run(args.toArray(String[]::new));
        return second.getBean(CanaryService.class);
    }

    int runsOf(String name) throws Exception {
        return Json.parse(call("GET", "/api/v1/experiments?name=" + name + "&limit=500", null).body()).size();
    }

    @Test
    void aDueCanaryRunsOnceAcrossTwoServers() throws Exception {
        CanaryService other = startSecond();
        String base = Json.parse(call("POST", "/api/v1/gate", "{\"config\":\"security.yaml\"}").body()).path("experimentId").asString();
        assertThat(call("PUT", "/api/v1/baselines/sec", "{\"experimentId\":\"" + base + "\"}").statusCode()).isEqualTo(200);
        assertThat(call("PUT", "/api/v1/schedules/sec-check",
                "{\"configPath\":\"security.yaml\",\"baseline\":\"sec\",\"cron\":\"0 * * * * *\"}").statusCode()).isEqualTo(200);
        int before = runsOf("retail-security");
        // A new schedule waits for its next cron time, so let it count from a few minutes ago.
        var saved = schedules.list("default").getFirst();
        schedules.put(new ScheduleStore.Schedule(saved.tenant(), saved.name(), saved.configPath(), saved.baseline(), saved.cron(), saved.webhookUrl(),
                true, java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(300)), null, null, null));

        var start = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(4)) {
            List<Future<?>> ticks = new ArrayList<>();
            for (CanaryService s : List.of(first, other, first, other)) {
                ticks.add(pool.submit(() -> {
                    start.await();
                    s.tick();
                    return null;
                }));
            }
            start.countDown();
            for (var t : ticks) t.get();
        }
        // Checks run on threads of their own.
        for (int i = 0; i < 1200 && !List.of("NONE", "FAILED").contains(String.valueOf(schedules.list("default").getFirst().lastOutcome())); i++) Thread.sleep(50);
        assertThat(runsOf("retail-security")).isEqualTo(before + 1);
        assertThat(schedules.list("default")).filteredOn(s -> s.name().equals("sec-check")).singleElement()
                .satisfies(s -> {
                    assertThat(s.lastRunAt()).isNotNull();
                    assertThat(s.lastOutcome()).isEqualTo("NONE");
                });

        // Ticking again runs nothing: the schedule is not due until its next cron time, which is far from now.
        schedules.put(new ScheduleStore.Schedule(saved.tenant(), saved.name(), saved.configPath(), saved.baseline(), "0 0 0 1 1 *", saved.webhookUrl(),
                true, java.sql.Timestamp.from(java.time.Instant.now().minusSeconds(300)), null, null, null));
        first.tick();
        other.tick();
        Thread.sleep(500);
        assertThat(runsOf("retail-security")).isEqualTo(before + 1);
    }
}
