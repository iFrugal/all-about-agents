package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.api.store.JudgeCheckStore;
import com.lazydevs.agents.api.store.JudgeCheckStore.Check;
import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeResponse;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.server.canary.AlertSink;
import com.lazydevs.agents.server.review.JudgeChecks;
import com.lazydevs.agents.server.review.ReviewService;
import com.lazydevs.agents.server.service.EvalService;

/**
 * A scheduled judge drift check re-scores the labeled items with no cache; when the judge starts grading
 * differently behind the same name, agreement falls and a JUDGE alert is raised.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:judgechecks;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.canary.tick-ms=3600000", "agents.judge-checks.tick-ms=3600000"})
class JudgeChecksTest {

    static final AtomicBoolean drifted = new AtomicBoolean();

    /** The offline judge, until "drifted": then it grades every other case the other way. */
    @TestConfiguration
    static class DriftingJudge {
        @Bean @Primary JudgeGateway driftingJudge() {
            var offline = new OfflineJudge();
            return req -> {
                JudgeResponse r = offline.complete(req);
                if (!drifted.get() || req.prompt().hashCode() % 2 == 0) return r;
                double s = Json.parse(r.text()).path("score").asDouble();
                return new JudgeResponse(Json.write(Json.object().put("reasoning", "lenient now").put("score", 1.0 - s)), r.reportedModel(), false);
            };
        }
    }

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-judgechecks");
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
                  - {name: shape, type: contains, config: {value: "refund"}}
                  - {name: quality, type: llm_judge, gate: true, config: {rubric: "Did the agent resolve the refund request?"}}
                """);
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry r) {
        TestDb.use(r, "judgechecks");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @Autowired EvalService eval;
    @Autowired ReviewService reviews;
    @Autowired TraceStore traces;
    @Autowired JudgeChecks checks;
    @Autowired JudgeCheckStore store;
    @Autowired AlertSink alerts;

    static Trace trace(int i) {
        String out = i % 2 == 0 ? "Your refund " + i + " is issued." : "Sorry, I cannot help with case " + i + ".";
        Instant now = Instant.now();
        return new Trace(Trace.SCHEMA_VERSION, "case-" + i, 1, "support-bot@3", Trace.OK, null, Json.text(out), List.of(), null,
                new ModelInfo("m", "m-1", "fp"), Usage.ZERO, now, now, List.of(), List.of());
    }

    @Test
    void aJudgeThatChangesHowItGradesRaisesAnAlert() throws Exception {
        for (int i = 0; i < 40; i++) traces.save("default", "prod", "ext-" + i, trace(i), null);
        var p = eval.prepare(ws.resolve("judged.yaml"));
        var run = eval.run("default", p, Runner.Listener.NONE);
        reviews.enqueue("default", "test", run.id(), p.loaded().config().scorers(), p.loaded().config().judgeOrDefault(), 1.0, 0.15);
        for (var item : reviews.queue("default", ReviewService.OPEN, 100)) reviews.label("default", "alice", item.id(), item.judgePass(), "agree");
        String key = ReviewService.judgeKey(p.loaded().config().scorers().get(1), p.loaded().config().judgeOrDefault());
        assertThat(reviews.calibrate("default", "test", key).canGate()).isTrue();

        // Only LLM judges in a real config can be checked.
        assertThatThrownBy(() -> checks.put("default", "bob", "bad", "judged.yaml", "shape", "0 0 3 * * *", null, null, true))
                .hasMessageContaining("not an LLM judge");
        assertThatThrownBy(() -> checks.put("default", "bob", "bad", "judged.yaml", "nope", "0 0 3 * * *", null, null, true))
                .hasMessageContaining("no scorer named nope");
        assertThatThrownBy(() -> checks.put("default", "bob", "bad", "../x.yaml", "quality", "0 0 3 * * *", null, null, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> checks.put("default", "bob", "bad", "judged.yaml", "quality", "every night", null, null, true))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> checks.put("default", "bob", "bad", "judged.yaml", "quality", "0 0 3 * * *", "http://hooks.example.com", null, true))
                .hasMessageContaining("https");

        Check c = checks.put("default", "bob", "nightly", "judged.yaml", "quality", "0 0 3 * * *", null, null, true);
        assertThat(c.maxDrop()).isEqualTo(0.1);

        // Same judge behaviour: agreement holds, no alert.
        var same = checks.runOnce("default", "test", c);
        assertThat(same.alert()).isFalse();
        assertThat(same.calibration().kappa()).isEqualTo(1.0);
        assertThat(store.find("default", "nightly").orElseThrow().lastKappa()).isEqualTo(1.0);

        // The judge now grades differently behind the same name: agreement falls and an alert is raised.
        drifted.set(true);
        var moved = checks.runOnce("default", "test", store.find("default", "nightly").orElseThrow());
        assertThat(moved.alert()).isTrue();
        assertThat(moved.calibration().kappa()).isLessThan(0.9);
        assertThat(moved.headline()).contains("quality").contains("was 1.00").contains("no longer gates");
        var alert = alerts.recent("default", 10).get(0);
        assertThat(alert.id()).isEqualTo(moved.alertId());
        assertThat(alert.label()).isEqualTo("JUDGE");
        assertThat(alert.scheduleName()).isEqualTo("nightly");
        drifted.set(false);

        // Another tenant has no labels: the run is recorded as failed to measure, not as drift.
        checks.put("tenant-b", "bob", "nightly", "judged.yaml", "quality", "0 0 3 * * *", null, null, true);
        var none = checks.runOnce("tenant-b", "test", store.find("tenant-b", "nightly").orElseThrow());
        assertThat(none.alert()).isFalse();
        assertThat(store.find("tenant-b", "nightly").orElseThrow().lastError()).contains("no labeled items");
    }

    @Test
    void aCheckRunsAtItsNextCronTimeAfterItWasSavedOrLastRan() throws Exception {
        Timestamp created = Timestamp.from(Instant.parse("2026-12-22T10:00:00Z"));
        Check fresh = new Check("t", "n", "judged.yaml", "quality", "0 0 3 * * *", null, 0.1, true, created, null, null, null);
        assertThat(JudgeChecks.due(fresh, Instant.parse("2026-12-22T10:00:30Z"))).isFalse();
        assertThat(JudgeChecks.due(fresh, Instant.parse("2026-12-23T03:00:00Z"))).isTrue();
        Check failed = new Check("t", "n", "judged.yaml", "quality", "0 0 3 * * *", null, 0.1, true, created,
                Timestamp.from(Instant.parse("2026-12-23T03:00:05Z")), null, "provider down");
        assertThat(JudgeChecks.due(failed, Instant.parse("2026-12-23T03:00:40Z"))).isFalse();
        assertThat(JudgeChecks.due(failed, Instant.parse("2026-12-24T03:00:00Z"))).isTrue();
    }
}
