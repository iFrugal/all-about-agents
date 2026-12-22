package com.lazydevs.agents.server.review;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;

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

import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.api.store.JudgeCheckStore;
import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeResponse;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.server.TestApi;
import com.lazydevs.agents.server.TestDb;
import com.lazydevs.agents.server.canary.AlertSink;
import com.lazydevs.agents.server.canary.CheckRunner;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Workspace;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import tools.jackson.databind.JsonNode;

/** Scheduled judge checks follow the rules of the scheduled canaries, and a judge that cannot answer has not disagreed. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:judgerules;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=" + TestApi.ADMIN,
        "agents.calibration.min-items=38",
        "agents.canary.tick-ms=3600000", "agents.judge-checks.tick-ms=3600000"})
class JudgeCheckRulesTest {

    static final String DAILY = "0 0 3 * * *";
    static final AtomicInteger TENANTS = new AtomicInteger();
    static final AtomicInteger calls = new AtomicInteger();
    static final Set<String> askedFor = ConcurrentHashMap.newKeySet();
    /** What to do instead of grading, for the n-th call since the last reset; null grades. */
    static volatile IntFunction<String> instead = n -> null;
    static Path ws;

    @TestConfiguration
    static class Judge {
        @Bean @Primary JudgeGateway judge() {
            var offline = new OfflineJudge();
            return req -> {
                askedFor.add(String.valueOf(LlmCallContext.tenant()));
                String text = instead.apply(calls.getAndIncrement());
                return text == null ? offline.complete(req) : new JudgeResponse(text, "j", false);
            };
        }
    }

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-judgerules");
        Files.createDirectories(ws.resolve("datasets"));
        StringBuilder cases = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            cases.append("{\"id\":\"case-").append(i).append("\",\"input\":\"I want a refund ").append(i)
                    .append("\",\"expectations\":{\"quality\":{\"mustMention\":[\"refund\"]}}}\n");
        }
        Files.writeString(ws.resolve("datasets/support.jsonl"), cases);
        Files.writeString(ws.resolve("judged.yaml"), """
                name: support-judged
                dataset: datasets/support.jsonl
                target: {type: traces, options: {source: prod}}
                judge: {provider: test, model: j1}
                scorers:
                  - {name: quality, type: llm_judge, gate: true, config: {rubric: "Did the agent resolve the refund request?"}}
                """);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "judgerules");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired EvalService eval;
    @Autowired ReviewService reviews;
    @Autowired TraceStore traces;
    @Autowired JudgeCheckStore store;
    @Autowired Workspace workspace;
    @Autowired AlertSink alerts;
    @Autowired PlatformAudit audit;
    @Autowired JobLockStore locks;

    String tenant;
    TestApi api;

    /** A tenant whose judge has agreed with people on 40 labels, so it can gate. */
    @BeforeEach
    void measuredJudge() throws Exception {
        instead = n -> null;
        tenant = "judged" + TENANTS.incrementAndGet();
        api = TestApi.tenant(port, tenant);
        Instant now = Instant.now();
        for (int i = 0; i < 40; i++) {
            String out = i % 2 == 0 ? "Your refund " + i + " is issued." : "Sorry, I cannot help with case " + i + ".";
            traces.save(tenant, "prod", "ext-" + i, new Trace(Trace.SCHEMA_VERSION, "case-" + i, 1, "support-bot@3", Trace.OK, null, Json.text(out),
                    List.of(), null, new ModelInfo("m", "m-1", "fp"), Usage.ZERO, now, now, List.of(), List.of()), null);
        }
        var p = eval.prepare(ws.resolve("judged.yaml"));
        var run = eval.run(tenant, p, Runner.Listener.NONE);
        reviews.enqueue(tenant, "test", run.id(), p.loaded().config().scorers(), p.loaded().config().judgeOrDefault(), 1.0, 0.15);
        for (var item : reviews.queue(tenant, ReviewService.OPEN, 100)) reviews.label(tenant, "alice", item.id(), item.judgePass(), "agree");
        assertThat(api.ok("POST", "/calibrations", "{\"config\":\"judged.yaml\",\"scorer\":\"quality\"}").path("canGate").asBoolean()).isTrue();
        save("nightly", "");
        askedFor.clear();
        calls.set(0);
    }

    void save(String name, String more) throws Exception {
        api.ok("PUT", "/judge-checks/" + name, "{\"config\":\"judged.yaml\",\"scorer\":\"quality\",\"cron\":\"" + DAILY + "\"" + more + "}");
    }

    JsonNode check(String name) throws Exception {
        for (JsonNode c : api.get("/judge-checks")) if (name.equals(c.path("name").asString())) return c;
        throw new AssertionError("no check " + name);
    }

    static String refuse(String why) {
        throw new IllegalStateException(why);
    }

    /** The judge was not measured: that is an error on the check, and what was known about the judge stands. */
    void assertNotMeasured(String why) throws Exception {
        var r = api.call("POST", "/judge-checks/nightly/run", null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(500);
        assertThat(Json.parse(r.body()).path("error").asString()).contains(why);
        assertThat(check("nightly").path("lastError").asString()).contains(why);
        assertThat(check("nightly").path("lastKappa").isNull()).isTrue();
        assertThat(api.get("/alerts").isEmpty()).as("no drift alert").isTrue();
        assertThat(api.get("/calibrations")).as("no new measurement").hasSize(1);
        assertThat(api.get("/calibrations").get(0).path("canGate").asBoolean()).isTrue();
    }

    @Test
    void aJudgeThatIsRateLimitedOrDownHasNotDisagreed() throws Exception {
        instead = n -> refuse("rate limited by test:j1 after waiting 60 s, key " + TestApi.SECRET);
        assertNotMeasured("rate limited by test:j1");
        assertThat(check("nightly").toString()).doesNotContain(TestApi.SECRET);
        assertThat(calls.get()).as("it stops asking once too many calls failed").isLessThan(12);
    }

    @Test
    void tooManyRepliesThatAreNoVerdictAreAnErrorToo() throws Exception {
        instead = n -> n % 4 == 0 ? "I would rather not say." : null;
        assertNotMeasured("not JSON");
    }

    @Test
    void failedCallsNeverTakeTheRightToGateAway() throws Exception {
        // 3 of 40 is few, but it leaves 37 verdicts, and a judge needs 38 to gate.
        instead = n -> n < 3 ? refuse("simulated outage") : null;
        assertNotMeasured("simulated outage");
    }

    @Test
    void aFewFailedCallsAreLeftOut() throws Exception {
        instead = n -> n == 5 ? refuse("simulated outage") : null;
        JsonNode r = api.ok("POST", "/judge-checks/nightly/run", null);
        assertThat(r.path("n").asInt()).isEqualTo(39);
        assertThat(r.path("kappa").asDouble()).isEqualTo(1.0);
        assertThat(r.path("alert").asBoolean()).isFalse();
        assertThat(check("nightly").path("lastError").isNull()).isTrue();
        assertThat(askedFor).as("the tenant's own limits apply").containsExactly(tenant);
    }

    @Test
    void aCheckThatIsRunningIsNotStartedAgain() throws Exception {
        var release = new CountDownLatch(1);
        instead = n -> {
            try {
                assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return null;
        };
        var first = Thread.ofVirtual().start(() -> {
            try {
                api.call("POST", "/judge-checks/nightly/run", null);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        try {
            for (int i = 0; i < 200 && calls.get() == 0; i++) Thread.sleep(25);
            var second = Thread.ofVirtual().start(() -> {
                try {
                    assertThat(api.call("POST", "/judge-checks/nightly/run", null).statusCode()).isEqualTo(409);
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            second.join(Duration.ofSeconds(5));
            assertThat(second.isAlive()).as("refused at once").isFalse();
            assertThat(calls.get()).isEqualTo(1);
        } finally {
            release.countDown();
            first.join();
        }
    }

    // ---- when checks run, with a clock the test moves ----------------------------------------------------

    static final class Time extends Clock {
        volatile Instant now = Instant.parse("2026-03-02T20:33:00Z");

        void to(String at) {
            now = Instant.parse(at);
        }

        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId z) { return this; }
    }

    final Time time = new Time();

    JudgeChecks server() {
        // The check that measuredJudge saved counts from the real time, and those of other tests would be due as well.
        store.enabled().forEach(c -> store.delete(c.tenant(), c.name()));
        return another();
    }

    JudgeChecks another() {
        return new JudgeChecks(store, reviews, eval, workspace, alerts, audit, new CheckRunner("judge-check", locks, Duration.ofHours(2), time));
    }

    void put(JudgeChecks checks, String name, String cron, boolean enabled) throws Exception {
        checks.put(tenant, "bob", new JudgeChecks.Settings(name, "judged.yaml", "quality", cron, null, null, enabled));
    }

    static void tick(JudgeChecks checks) throws Exception {
        for (Thread t : checks.startDue()) assertThat(t.join(Duration.ofSeconds(60))).isTrue();
    }

    @Test
    void aNewCheckFirstRunsAtItsNextCronTimeAndThenOnce() throws Exception {
        var checks = server();
        put(checks, "daily", DAILY, true);
        assertThat(checks.next(checks.find(tenant, "daily").orElseThrow())).isEqualTo(Instant.parse("2026-03-03T03:00:00Z"));
        time.to("2026-03-03T02:59:50Z");
        tick(checks);
        assertThat(calls.get()).isZero();
        time.to("2026-03-03T03:00:10Z");
        tick(checks);
        tick(checks);
        assertThat(calls.get()).isEqualTo(40);
        assertThat(check("daily").path("lastKappa").asDouble()).isEqualTo(1.0);
        // Down over three cron times: one run catches up.
        time.to("2026-03-06T07:00:00Z");
        checks = another();
        tick(checks);
        tick(checks);
        assertThat(calls.get()).isEqualTo(80);
    }

    @Test
    void aNewCronAndTurningACheckOnCountFromThen() throws Exception {
        var checks = server();
        put(checks, "daily", DAILY, false);
        time.to("2026-03-05T06:30:00Z");
        tick(checks);
        assertThat(check("daily").path("nextRunAt").isNull()).isTrue();
        put(checks, "daily", DAILY, true);
        tick(checks);
        put(checks, "daily", "0 0 6 * * *", true);
        tick(checks);
        assertThat(calls.get()).isZero();
        time.to("2026-03-06T06:00:00Z");
        tick(checks);
        assertThat(calls.get()).isEqualTo(40);
    }

    @Test
    void aFailedCheckUsesUpItsTimeAndSaysWhy() throws Exception {
        var checks = server();
        put(checks, "daily", DAILY, true);
        instead = n -> refuse("rate limited by test:j1");
        time.to("2026-03-03T03:00:10Z");
        tick(checks);
        assertThat(check("daily").path("lastError").asString()).contains("rate limited by test:j1");
        assertThat(check("daily").path("lastRunAt").asString()).isEqualTo("2026-03-03T03:00:10Z");
        assertThat(api.get("/alerts").isEmpty()).isTrue();
        time.to("2026-03-03T03:01:10Z");
        assertThat(checks.startDue()).as("not again before its next time").isEmpty();
        instead = n -> null;
        time.to("2026-03-04T03:00:10Z");
        tick(checks);
        assertThat(check("daily").path("lastError").isNull()).isTrue();
        assertThat(check("daily").path("lastKappa").asDouble()).isEqualTo(1.0);
    }

    @Test
    void aSlowCheckHoldsUpNoOtherAndRunsOnOneServer() throws Exception {
        var checks = server();
        var other = another();
        var release = new CountDownLatch(1);
        // Of the two checks, whichever asks first is the slow one.
        instead = n -> {
            try {
                if (n == 0) assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return null;
        };
        put(checks, "a", "0 * * * * *", true);
        put(checks, "b", "0 * * * * *", true);
        time.to("2026-03-02T20:34:00Z");
        var threads = new java.util.ArrayList<>(checks.startDue());
        assertThat(threads).hasSize(2);
        threads.addAll(other.startDue());
        try {
            for (int i = 0; i < 400 && done() == 0; i++) Thread.sleep(25);
            assertThat(done()).as("the other one finished").isEqualTo(1);
        } finally {
            release.countDown();
        }
        for (Thread t : threads) assertThat(t.join(Duration.ofSeconds(30))).isTrue();
        assertThat(done()).isEqualTo(2);
        assertThat(calls.get()).as("each ran on one server").isEqualTo(80);
    }

    long done() throws Exception {
        long n = 0;
        for (JsonNode c : api.get("/judge-checks")) if (c.path("lastKappa").isNumber()) n++;
        return n;
    }

    @Test
    void aSaveKeepsTheWebhookUnlessItIsReplacedOrCleared() throws Exception {
        String url = "https://hooks.example.com/services/T000-B000-notforlogs";
        store.put(new JudgeCheckStore.Check(tenant, "nightly", "judged.yaml", "quality", DAILY, url, 0.1, false, null, null, null, null, null));
        save("nightly", ",\"enabled\":false,\"webhookUrl\":null");
        assertThat(check("nightly").path("webhook").asBoolean()).isTrue();
        assertThat(store.find(tenant, "nightly").orElseThrow().webhookUrl()).isEqualTo(url);
        var refused = api.call("PUT", "/judge-checks/nightly", "{\"config\":\"judged.yaml\",\"scorer\":\"quality\",\"cron\":\"" + DAILY + "\",\"webhookUrl\":\"" + url + "x\"}");
        assertThat(refused.statusCode()).isEqualTo(400);
        assertThat(refused.body()).contains("AGENTS_ALERT_HOSTS").doesNotContain("notforlogs");
        save("nightly", ",\"enabled\":false,\"webhookUrl\":\"\"");
        assertThat(store.find(tenant, "nightly").orElseThrow().webhookUrl()).isNull();
        assertThat(api.call("GET", "/audit", null).body()).contains("judge-check.put").doesNotContain("notforlogs");
    }

    @Test
    void aCheckCutOffByAStopSaysSoAndMeasuresNothing() throws Exception {
        var checks = server();
        put(checks, "daily", DAILY, true);
        var stopped = new CountDownLatch(1);
        // From the stop on, the judge says the opposite of what it said before.
        instead = n -> {
            if (n < 10) return null;
            try {
                assertThat(stopped.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return "{\"reasoning\":\"no\",\"score\":0}";
        };
        time.to("2026-03-03T03:00:10Z");
        var threads = checks.startDue();
        for (int i = 0; i < 400 && calls.get() < 11; i++) Thread.sleep(25);
        checks.stop();
        assertThat(store.find(tenant, "daily").orElseThrow().lastError()).contains("server stopped");
        stopped.countDown();
        for (Thread t : threads) assertThat(t.join(Duration.ofSeconds(30))).isTrue();
        assertThat(calls.get()).as("no further calls").isEqualTo(11);
        assertThat(store.find(tenant, "daily").orElseThrow().lastError()).contains("server stopped");
        assertThat(api.get("/alerts").isEmpty()).isTrue();
        assertThat(api.get("/calibrations")).as("no new measurement").hasSize(1);
        assertThat(api.get("/calibrations").get(0).path("canGate").asBoolean()).isTrue();
    }

    @Test
    void aCheckWhoseServerDiedIsShownAsCutOffOnceItsLockRanOut() throws Exception {
        var checks = server();
        put(checks, "daily", DAILY, true);
        time.to("2026-03-03T03:00:10Z");
        assertThat(store.claim(tenant, "daily", time.now, time.now)).isTrue();
        assertThat(checks.find(tenant, "daily").orElseThrow().lastError()).isNull();
        time.to("2026-03-03T05:00:11Z");
        assertThat(checks.find(tenant, "daily").orElseThrow().lastError()).contains("server stopped");
        assertThat(checks.list(tenant)).filteredOn(c -> c.name().equals("daily")).first().extracting(c -> c.lastError()).asString().contains("server stopped");
    }
}
