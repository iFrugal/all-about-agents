package com.lazydevs.agents.server.canary;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.store.JobLockStore;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.api.store.ScheduleStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.providers.ModelCatalog;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import com.lazydevs.agents.server.TestApi;
import com.lazydevs.agents.server.TestDb;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Workspace;
import tools.jackson.databind.JsonNode;

/** Scheduled checks over time, with a clock the test moves: when they run, how a failure is handled, and who hears of a drop. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:mem:schedules;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.api.token=" + TestApi.ADMIN,
        "agents.canary.tick-ms=3600000"})
class CanaryScheduleTest {

    static final String DAILY = "0 0 6 * * *";
    static final String WEBHOOK_SECRET = "T000-B000-notforlogs";
    static Path ws;
    static final AtomicInteger TENANTS = new AtomicInteger();

    static final class Time extends Clock {
        volatile Instant now = Instant.parse("2026-03-02T20:33:00Z");

        void to(String at) {
            now = Instant.parse(at);
        }

        @Override public Instant instant() { return now; }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId z) { return this; }
    }

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-schedules");
        Files.createDirectories(ws.resolve("datasets"));
        var cases = new StringBuilder();
        for (int i = 0; i < 40; i++) cases.append("{\"id\":\"c").append(i).append("\",\"input\":\"q\",\"expectations\":{\"says\":[\"good\"]}}\n");
        Files.writeString(ws.resolve("datasets/forty.jsonl"), cases);
        Files.writeString(ws.resolve("datasets/one.jsonl"), "{\"id\":\"c1\",\"input\":\"q\",\"expectations\":{\"says\":[\"good\"]}}\n");
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "schedules");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @LocalServerPort int port;
    @Autowired ModelCatalog catalog;
    @Autowired ScheduleStore schedules;
    @Autowired JobLockStore locks;
    @Autowired EvalService eval;
    @Autowired ResultStore results;
    @Autowired AlertSink alerts;
    @Autowired Workspace workspace;

    final Time time = new Time();
    final AtomicInteger calls = new AtomicInteger();
    String tenant;
    TestApi api;
    CanaryService canary;

    /** A tenant with an agent, a config "NAME.yaml" and a baseline "main"; every model call is counted. */
    @BeforeEach
    void setUp() throws Exception {
        // Schedules of earlier tests would be due as well.
        schedules.enabled().forEach(s -> schedules.put(new ScheduleStore.Schedule(s.tenant(), s.name(), s.configPath(), s.baseline(), s.cron(),
                null, false, s.countsFrom(), null, null, null)));
        tenant = "team" + TENANTS.incrementAndGet();
        api = TestApi.tenant(port, tenant);
        canary = server();
        answer("one", () -> "good");
        config("one");
        ok("PUT", "/baselines/main", "{\"experimentId\":\"" + api.eval("one.yaml").path("id").asString() + "\"}");
        calls.set(0);
    }

    CanaryService server() {
        return new CanaryService(schedules, eval, results, alerts, workspace, locks, Duration.ofHours(2), time);
    }

    JsonNode ok(String method, String path, String body) throws Exception {
        return api.ok(method, path, body);
    }

    void answer(String name, Supplier<String> text) throws Exception {
        catalog.register(new ScriptedModel("test:" + tenant + "-" + name, r -> {
            calls.incrementAndGet();
            return new ModelReply(text.get(), List.of(), new Usage(10, 2, 0), "m", null);
        }));
        if (api.call("GET", "/agents/" + name, null).statusCode() == 404) {
            ok("POST", "/agents", "{\"kind\":\"api\",\"api\":{\"name\":\"" + name + "\",\"version\":\"1\",\"route\":{\"fallback\":[\"test:" + tenant + "-" + name + "\"]}}}");
        }
    }

    static void config(String agent) throws Exception {
        Files.writeString(ws.resolve(agent + ".yaml"), """
                name: %s
                dataset: datasets/one.jsonl
                target: {type: agent, retries: 0, timeoutSeconds: 60, options: {agent: %s}}
                scorers: [{name: says, type: contains}]
                """.formatted(agent, agent));
    }

    void save(String name, String config, String cron, boolean enabled) throws Exception {
        canary.upsert(tenant, new CanaryService.Settings(name, config, "main", cron, null, enabled));
    }

    /** One tick, and every check it started, finished. */
    void tick() throws Exception {
        for (Thread t : canary.startDue()) assertThat(t.join(Duration.ofSeconds(60))).isTrue();
    }

    JsonNode schedule(String name) throws Exception {
        for (JsonNode s : api.get("/schedules")) if (name.equals(s.path("name").asString())) return s;
        throw new AssertionError("no schedule " + name);
    }

    /** The schedule as a server with the clock of the test shows it. */
    CanaryService.Schedule shown(String name) {
        return canary.list(tenant).stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow();
    }

    @Test
    void aNewScheduleFirstRunsAtItsNextCronTime() throws Exception {
        save("daily", "one.yaml", DAILY, true);
        assertThat(canary.list(tenant).getFirst().nextRunAt().toInstant()).isEqualTo(Instant.parse("2026-03-03T06:00:00Z"));
        tick();
        time.to("2026-03-03T05:59:50Z");
        tick();
        assertThat(calls.get()).isZero();
        time.to("2026-03-03T06:00:10Z");
        tick();
        tick();
        assertThat(calls.get()).isEqualTo(1);
        assertThat(schedule("daily").path("lastOutcome").asString()).isEqualTo("NONE");

        // The server was down over three cron times: one run catches up.
        time.to("2026-03-06T07:00:00Z");
        canary = server();
        tick();
        tick();
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void anEditKeepsTheLastRunAndANewCronCountsFromTheEdit() throws Exception {
        save("daily", "one.yaml", DAILY, true);
        time.to("2026-03-03T06:00:10Z");
        tick();
        assertThat(calls.get()).isEqualTo(1);
        time.to("2026-03-03T09:00:00Z");
        save("daily", "one.yaml", DAILY, true);
        assertThat(canary.list(tenant).getFirst().lastRunAt().toInstant()).isEqualTo(Instant.parse("2026-03-03T06:00:10Z"));
        tick();
        assertThat(calls.get()).as("an edit does not run it").isEqualTo(1);

        // 08:00 has passed today, so the new time is tomorrow's.
        save("daily", "one.yaml", "0 0 8 * * *", true);
        tick();
        assertThat(calls.get()).isEqualTo(1);
        time.to("2026-03-04T08:00:00Z");
        tick();
        assertThat(calls.get()).isEqualTo(2);
    }

    @Test
    void aScheduleThatIsOffNeverRunsAndCountsFromWhenItIsTurnedOn() throws Exception {
        save("daily", "one.yaml", DAILY, false);
        time.to("2026-03-05T06:30:00Z");
        tick();
        assertThat(calls.get()).isZero();
        assertThat(schedule("daily").path("nextRunAt").isNull()).isTrue();
        save("daily", "one.yaml", DAILY, true);
        tick();
        assertThat(calls.get()).isZero();
        time.to("2026-03-06T06:00:01Z");
        tick();
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aFailedCheckUsesUpItsTimeAndSaysWhy() throws Exception {
        Files.copy(ws.resolve("one.yaml"), ws.resolve("broken.yaml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        save("daily", "broken.yaml", DAILY, true);
        Files.writeString(ws.resolve("broken.yaml"), "name: x\ndataset: datasets/" + TestApi.SECRET + ".jsonl\ntarget: {type: agent, options: {agent: one}}\nscorers: [{type: exact}]\n");
        time.to("2026-03-03T06:00:10Z");
        tick();
        JsonNode s = schedule("daily");
        assertThat(s.path("lastOutcome").asString()).isEqualTo("FAILED");
        assertThat(s.path("lastError").asString()).contains("could not read").doesNotContain(ws.toString()).doesNotContain(TestApi.SECRET);
        assertThat(canary.list(tenant).getFirst().lastRunAt().toInstant()).isEqualTo(time.now);
        time.to("2026-03-03T06:00:40Z");
        assertThat(canary.startDue()).as("not again before its next time").isEmpty();

        // The next one works, and the error is gone.
        config("one");
        Files.copy(ws.resolve("one.yaml"), ws.resolve("broken.yaml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        time.to("2026-03-04T06:00:10Z");
        tick();
        assertThat(schedule("daily").path("lastOutcome").asString()).isEqualTo("NONE");
        assertThat(schedule("daily").path("lastError").isNull()).isTrue();
    }

    @Test
    void aMissingBaselineIsRefusedOnSave() throws Exception {
        var r = api.call("PUT", "/schedules/daily", "{\"configPath\":\"one.yaml\",\"baseline\":\"nope\",\"cron\":\"" + DAILY + "\"}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(400);
        assertThat(r.body()).contains("no baseline named 'nope'");
        assertThat(api.get("/schedules").isEmpty()).isTrue();
    }

    @Test
    void aWebhookThatCannotReceiveAlertsIsRefusedOnSave() throws Exception {
        String body = "{\"configPath\":\"one.yaml\",\"baseline\":\"main\",\"cron\":\"" + DAILY + "\",\"webhookUrl\":\"%s\",\"enabled\":%s}";
        for (String url : List.of("https://hooks.example.com/" + WEBHOOK_SECRET, "http://169.254.169.254/" + WEBHOOK_SECRET, "https://bad host/" + WEBHOOK_SECRET)) {
            var r = api.call("PUT", "/schedules/daily", body.formatted(url, true));
            assertThat(r.statusCode()).as(r.body()).isEqualTo(400);
            assertThat(r.body()).contains("AGENTS_ALERT_HOSTS").doesNotContain(WEBHOOK_SECRET);
        }
        // One from before this check: its alert is refused, which shows on the alert, and it can still be turned off.
        String url = "https://hooks.example.com/" + WEBHOOK_SECRET;
        schedules.put(new ScheduleStore.Schedule(tenant, "old", "one.yaml", "main", DAILY, url, true, Timestamp.from(time.now), null, null, null));
        Files.writeString(ws.resolve("forty.yaml"), Files.readString(ws.resolve("one.yaml")).replace("one.jsonl", "forty.jsonl"));
        ok("PUT", "/baselines/main", "{\"experimentId\":\"" + api.eval("forty.yaml").path("id").asString() + "\"}");
        answer("one", () -> "bad");
        schedules.put(new ScheduleStore.Schedule(tenant, "old", "forty.yaml", "main", DAILY, url, true, Timestamp.from(time.now), null, null, null));
        assertThat(ok("POST", "/schedules/old/run", null).path("alert").asBoolean()).isTrue();
        assertThat(schedule("old").path("lastOutcome").asString()).isEqualTo("DROPPED");
        JsonNode alert = api.get("/alerts").get(0);
        assertThat(alert.path("delivery").asString()).isEqualTo("REFUSED");
        assertThat(alert.path("deliveryDetail").asString()).contains("allowlist").doesNotContain(WEBHOOK_SECRET);
        assertThat(ok("PUT", "/schedules/old", body.formatted(url, false).replace("one.yaml", "forty.yaml")).path("schedule").asString()).isEqualTo("old");
        assertThat(api.call("GET", "/audit", null).body()).contains("schedule.put").doesNotContain(WEBHOOK_SECRET);
    }

    @Test
    void theWebhookAddressIsMaskedForEveryoneAndKeptUnlessItIsReplacedOrCleared() throws Exception {
        String url = "https://hooks.example.com:8443/services/" + WEBHOOK_SECRET + "?token=" + WEBHOOK_SECRET, mask = "https://hooks.example.com:8443/***";
        schedules.put(new ScheduleStore.Schedule(tenant, "nightly", "one.yaml", "main", DAILY, url, true, Timestamp.from(time.now), null, null, null));
        assertThat(api.call("GET", "/schedules", null).body()).doesNotContain(WEBHOOK_SECRET);
        assertThat(schedule("nightly").path("webhookUrl").asString()).isEqualTo(mask);

        // Without one, and with the masked form sent back, the stored one stays. Its host is not on the allowlist, so the check is off here.
        String body = "{\"configPath\":\"one.yaml\",\"baseline\":\"main\",\"cron\":\"" + DAILY + "\",\"enabled\":false%s}";
        for (String sent : List.of("", ",\"webhookUrl\":null", ",\"webhookUrl\":\"" + mask + "\"")) {
            ok("PUT", "/schedules/nightly", body.formatted(sent));
            assertThat(stored("nightly")).as(sent).isEqualTo(url);
        }
        // A changed masked form is no address, and neither is one for a schedule that has none.
        for (String sent : List.of("https://hooks.example.com/***", "https://evil.example.com/***")) {
            var r = api.call("PUT", "/schedules/nightly", body.formatted(",\"webhookUrl\":\"" + sent + "\""));
            assertThat(r.statusCode()).isEqualTo(400);
            assertThat(r.body()).contains("full address").doesNotContain(WEBHOOK_SECRET);
        }
        assertThat(api.call("PUT", "/schedules/new", body.formatted(",\"webhookUrl\":\"" + mask + "\"")).statusCode()).isEqualTo(400);
        assertThat(stored("nightly")).isEqualTo(url);

        ok("PUT", "/schedules/nightly", body.formatted(",\"webhookUrl\":\"\""));
        assertThat(stored("nightly")).isNull();
        assertThat(schedule("nightly").path("webhookUrl").isNull()).isTrue();
    }

    String stored(String name) {
        return schedules.list(tenant).stream().filter(s -> s.name().equals(name)).findFirst().orElseThrow().webhookUrl();
    }

    @Test
    void runNowIsAuditedAndRecordsItsOutcome() throws Exception {
        ok("PUT", "/schedules/hand", "{\"configPath\":\"one.yaml\",\"baseline\":\"main\",\"cron\":\"" + DAILY + "\"}");
        ok("POST", "/schedules/hand/run", null);
        assertThat(schedule("hand").path("lastOutcome").asString()).isEqualTo("NONE");
        assertThat(api.call("GET", "/audit", null).body()).contains("schedule.run");

        Files.writeString(ws.resolve("one.yaml"), "name: [\n");
        var r = api.call("POST", "/schedules/hand/run", null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(400);
        assertThat(schedule("hand").path("lastOutcome").asString()).isEqualTo("FAILED");
        assertThat(schedule("hand").path("lastError").asString()).contains("one.yaml line");
        assertThat(Json.parse(r.body()).path("error").asString()).isEqualTo(schedule("hand").path("lastError").asString());
    }

    @Test
    void aSlowCheckHoldsUpNoOtherAndIsNotStartedTwice() throws Exception {
        var release = new CountDownLatch(1);
        var slowCalls = new AtomicInteger();
        answer("slow", () -> {
            slowCalls.incrementAndGet();
            try {
                assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return "good";
        });
        config("slow");
        save("a-slow", "slow.yaml", "0 * * * * *", true);
        save("b-quick", "one.yaml", "0 * * * * *", true);
        time.to("2026-03-02T20:34:00Z");
        var threads = canary.startDue();
        assertThat(threads).hasSize(2);
        for (int i = 0; i < 200 && !"NONE".equals(schedule("b-quick").path("lastOutcome").asString(null)); i++) Thread.sleep(25);
        assertThat(schedule("b-quick").path("lastOutcome").asString()).isEqualTo("NONE");
        for (int i = 0; i < 200 && slowCalls.get() == 0; i++) Thread.sleep(25);
        assertThat(shown("a-slow").lastOutcome()).isEqualTo(CanaryService.CheckOutcome.STARTED);

        // The next minute comes while the slow one still runs; asking for it by hand is refused.
        time.to("2026-03-02T20:35:00Z");
        for (Thread t : canary.startDue()) t.join(Duration.ofSeconds(30));
        assertThat(slowCalls.get()).isEqualTo(1);
        var slow = canary.list(tenant).getFirst();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> canary.runNow(tenant, slow.name())).isInstanceOf(CheckRunner.AlreadyRunning.class);
        release.countDown();
        for (Thread t : threads) t.join(Duration.ofSeconds(30));
        assertThat(schedule("a-slow").path("lastOutcome").asString()).isEqualTo("NONE");
    }

    @Test
    void twoServersRunADueCheckOnce() throws Exception {
        save("daily", "one.yaml", DAILY, true);
        var other = server();
        time.to("2026-03-03T06:00:10Z");
        var threads = new java.util.ArrayList<>(canary.startDue());
        threads.addAll(other.startDue());
        for (Thread t : threads) t.join(Duration.ofSeconds(30));
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aCheckThatIsRunningIsNotStartedOnAnotherServer() throws Exception {
        var release = new CountDownLatch(1);
        answer("one", () -> {
            try {
                assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return "good";
        });
        save("minutely", "one.yaml", "0 * * * * *", true);
        var other = server();
        time.to("2026-03-02T20:34:00Z");
        var threads = canary.startDue();
        for (int i = 0; i < 200 && calls.get() == 0; i++) Thread.sleep(25);

        // The next minute, and a person who asks for it, both come to the other server.
        time.to("2026-03-02T20:35:00Z");
        for (Thread t : other.startDue()) t.join(Duration.ofSeconds(30));
        assertThat(calls.get()).isEqualTo(1);
        var running = other.list(tenant).getFirst();
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> other.runNow(tenant, running.name())).isInstanceOf(CheckRunner.AlreadyRunning.class);
        assertThat(shown("minutely").lastOutcome()).isEqualTo(CanaryService.CheckOutcome.STARTED);

        // Its time was not used up: it runs as soon as the first check has ended.
        release.countDown();
        for (Thread t : threads) t.join(Duration.ofSeconds(30));
        for (Thread t : other.startDue()) t.join(Duration.ofSeconds(30));
        assertThat(calls.get()).isEqualTo(2);
        assertThat(other.startDue()).isEmpty();
    }

    @Test
    void aServerThatDiedDuringACheckDoesNotBlockItForever() throws Exception {
        save("daily", "one.yaml", DAILY, true);
        time.to("2026-03-03T06:00:10Z");
        // What a server leaves behind when it dies after it took the check.
        assertThat(locks.tryLock("canary:" + tenant + "/daily", "dead", time.now, Duration.ofHours(2))).isPresent();
        assertThat(schedules.claim(tenant, "daily", time.now, time.now)).isTrue();
        time.to("2026-03-03T07:00:00Z");
        tick();
        assertThat(calls.get()).isZero();
        time.to("2026-03-04T06:00:10Z");
        tick();
        assertThat(calls.get()).isEqualTo(1);
        assertThat(schedule("daily").path("lastOutcome").asString()).isEqualTo("NONE");
    }

    @Test
    void aServerThatIsStoppedDuringACheckGivesItsLockBack() throws Exception {
        var release = new CountDownLatch(1);
        answer("one", () -> {
            try {
                assertThat(release.await(30, TimeUnit.SECONDS)).isTrue();
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return "good";
        });
        save("daily", "one.yaml", DAILY, true);
        time.to("2026-03-03T06:00:10Z");
        var threads = canary.startDue();
        for (int i = 0; i < 200 && calls.get() == 0; i++) Thread.sleep(25);
        canary.stop();
        assertThat(locks.tryLock("canary:" + tenant + "/daily", "other", time.now, Duration.ofHours(2))).isPresent();
        release.countDown();
        for (Thread t : threads) t.join(Duration.ofSeconds(30));
        assertThat(locks.tryLock("canary:" + tenant + "/daily", "third", time.now, Duration.ofHours(2))).as("the end of the old check leaves the new lock alone").isEmpty();
    }

    @Test
    void aCheckCutOffByAStopSaysSoAndDrawsNoConclusion() throws Exception {
        // Every answer after the stop is wrong, which looks like a drop.
        answer("one", () -> {
            var wait = com.lazydevs.agents.eval.limit.RateLimitWait.current();
            try {
                for (int i = 0; i < 1000 && !wait.stopped(); i++) Thread.sleep(20);
            } catch (InterruptedException e) {
                throw new IllegalStateException(e);
            }
            return wait.stopped() ? "bad" : "never stopped";
        });
        Files.writeString(ws.resolve("forty.yaml"), Files.readString(ws.resolve("one.yaml")).replace("one.jsonl", "forty.jsonl"));
        save("daily", "forty.yaml", DAILY, true);
        int runs = api.get("/experiments").size();
        time.to("2026-03-03T06:00:10Z");
        var threads = canary.startDue();
        for (int i = 0; i < 200 && calls.get() == 0; i++) Thread.sleep(25);
        canary.stop();
        assertThat(shown("daily").lastOutcome()).isEqualTo(CanaryService.CheckOutcome.FAILED);
        assertThat(shown("daily").lastError()).contains("server stopped");
        for (Thread t : threads) assertThat(t.join(Duration.ofSeconds(15))).as("its waits end").isTrue();
        assertThat(shown("daily").lastOutcome()).isEqualTo(CanaryService.CheckOutcome.FAILED);
        assertThat(api.get("/alerts").isEmpty()).as("nothing was measured, so there is no alert").isTrue();
        assertThat(api.get("/experiments")).as("and no run to compare with").hasSize(runs);
        time.to("2026-03-03T06:01:00Z");
        assertThat(server().startDue()).as("its cron time is used up").isEmpty();
    }

    @Test
    void aCheckWhoseServerDiedIsShownAsCutOffOnceItsLockRanOut() throws Exception {
        save("daily", "one.yaml", DAILY, true);
        time.to("2026-03-03T06:00:10Z");
        assertThat(schedules.claim(tenant, "daily", time.now, time.now)).isTrue();
        time.to("2026-03-03T07:59:00Z");
        assertThat(canary.list(tenant).getFirst().lastOutcome()).as("it may still be running").isEqualTo(CanaryService.CheckOutcome.STARTED);
        time.to("2026-03-03T08:00:11Z");
        assertThat(canary.list(tenant).getFirst().lastOutcome()).isEqualTo(CanaryService.CheckOutcome.FAILED);
        assertThat(canary.list(tenant).getFirst().lastError()).contains("server stopped");
        assertThat(api.get("/alerts").isEmpty()).isTrue();
    }
}
