package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.lazydevs.agents.server.review.ReviewService;
import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.server.service.Promoter;
import com.lazydevs.agents.api.store.TraceStore;
import com.lazydevs.agents.server.tenancy.PlatformAudit;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.Span;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Trace;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.run.Runner;

/**
 * Phase 2 end to end on imported traces: an uncalibrated judge is advisory, reviewers label its verdicts, the
 * judge calibrates and starts gating, a recheck finds no change, PII never reaches storage, and a trace is
 * promoted into the dataset inside the workspace only.
 */
@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:review;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"})
class ReviewAndCalibrationTest {

    /** Stands in for a real provider: the "test:j1" judge answers like the offline heuristic. */
    @TestConfiguration
    static class FakeJudge {
        @Bean @Primary JudgeGateway fakeJudge() {
            return new OfflineJudge();
        }
    }

    static Path ws;

    @BeforeAll
    static void workspace() throws Exception {
        ws = Files.createTempDirectory("agents-review");
        Files.createDirectories(ws.resolve("datasets"));
        StringBuilder cases = new StringBuilder();
        for (int i = 0; i < 40; i++) {
            cases.append("{\"id\":\"case-").append(i).append("\",\"input\":\"I want a refund\",\"expectations\":{\"quality\":{\"mustMention\":[\"refund\"]}}}\n");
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
        TestDb.use(r, "review");
        r.add("agents.workspace", () -> ws.toString());
        r.add("agents.home", () -> ws.resolve(".all-about-agents").toString());
    }

    @Autowired EvalService eval;
    @Autowired ReviewService reviews;
    @Autowired TraceStore traces;
    @Autowired Promoter promoter;
    @Autowired PlatformAudit audit;

    static Trace trace(int i) {
        String out = i % 2 == 0 ? "Your refund is issued. Receipt sent to jane.doe@example.com." : "Sorry, I cannot help. Call +1 415-555-0134.";
        var call = new ToolCall("get_order", Json.parse("{\"order_id\":\"#W" + (1000 + i) + "\"}"), Json.parse("{\"status\":\"delivered\"}"), ToolCall.ALLOWED, null);
        Instant now = Instant.now();
        var span = new Span("s1", null, Span.AGENT, "invoke_agent", Json.text("I want a refund for #W" + (1000 + i)), Json.text(out), now, now, null, null, null);
        return new Trace(Trace.SCHEMA_VERSION, "case-" + i, 1, "support-bot@3", Trace.OK, null, Json.text(out), List.of(call),
                Json.parse("{\"refunds\":" + (i % 2 == 0 ? 1 : 0) + "}"), new ModelInfo("m", "m-1", "fp"), Usage.ZERO, now, now, List.of(span), List.of());
    }

    @Test
    void reviewCalibrateGateRecheckAndPromote() throws Exception {
        String first = null;
        for (int i = 0; i < 40; i++) {
            String id = traces.save("default", "prod", "ext-" + i, trace(i), null);
            first = first == null ? id : first;
        }
        // Personal data is gone before storage; identity fields are kept.
        Trace stored = traces.find("default", first).orElseThrow();
        assertThat(stored.output().asString()).contains("[EMAIL]").doesNotContain("jane.doe");
        assertThat(stored.caseId()).isEqualTo("case-0");
        assertThat(traces.find("other", first)).isEmpty();

        var p = eval.prepare(ws.resolve("judged.yaml"));
        assertThat(eval.advisoryJudges("default", p)).containsExactly("quality");

        // 1. Uncalibrated: the judge reports but does not gate.
        var run1 = eval.run("default", p, Runner.Listener.NONE);
        var odd = run1.results().stream().filter(r -> r.caseId().equals("case-1")).findFirst().orElseThrow();
        assertThat(odd.scores().get("quality").passed()).isFalse();
        assertThat(odd.scores().get("quality").metadata()).containsEntry("advisory", true);
        assertThat(odd.gateFailed()).isNull();

        // 2. Queue every verdict and label them; reviewers disagree on two.
        int queued = reviews.enqueue("default", "test", run1.id(), p.loaded().config().scorers(), p.loaded().config().judgeOrDefault(), 1.0, 0.15);
        assertThat(queued).isEqualTo(40);
        assertThat(reviews.enqueue("default", "test", run1.id(), p.loaded().config().scorers(), p.loaded().config().judgeOrDefault(), 1.0, 0.15)).isZero();
        int k = 0;
        for (var item : reviews.queue("default", ReviewService.OPEN, 100)) {
            boolean human = k++ < 2 ? !item.judgePass() : item.judgePass();
            reviews.label("default", "alice", item.id(), human, "checked");
        }
        assertThat(reviews.queue("default", ReviewService.OPEN, 100)).isEmpty();
        var detail = reviews.detail("default", reviews.queue("default", ReviewService.LABELED, 1).get(0).id()).orElseThrow();
        assertThat(detail.judge()).isNotNull();
        assertThat(detail.output()).isNotNull();
        assertThat(detail.labels()).isNotEmpty();

        // 3. Calibrate: 38 of 40 agree, kappa 0.9, so the judge may gate.
        String key = ReviewService.judgeKey(p.loaded().config().scorers().get(0), p.loaded().config().judgeOrDefault());
        var cal = reviews.calibrate("default", "test", key);
        assertThat(cal.n()).isEqualTo(40);
        assertThat(cal.kappa()).isCloseTo(0.9, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(cal.canGate()).isTrue();
        assertThat(eval.advisoryJudges("default", p)).isEmpty();
        assertThat(eval.advisoryJudges("tenant-b", p)).containsExactly("quality");

        var run2 = eval.run("default", p, Runner.Listener.NONE);
        var odd2 = run2.results().stream().filter(r -> r.caseId().equals("case-1")).findFirst().orElseThrow();
        assertThat(odd2.gateFailed()).isEqualTo("quality");
        assertThat(run2.summary().passRate()).isCloseTo(0.5, org.assertj.core.data.Offset.offset(1e-9));

        // 4. Recheck with no cache: same judge behaviour, no flips, same agreement.
        var re = reviews.recheck("default", "test", p, "quality", eval.uncachedJudge());
        assertThat(re.n()).isEqualTo(40);
        assertThat(re.kappa()).isCloseTo(cal.kappa(), org.assertj.core.data.Offset.offset(1e-9));

        // 5. Promote a trace into a dataset inside the workspace; nothing outside it.
        var c = promoter.promote("default", "test", first, "datasets/promoted.jsonl", null, List.of("end_state", "tool_calls"));
        assertThat(c.at("/expectations/tool_calls/calls/0/name").asString()).isEqualTo("get_order");
        assertThat(c.at("/input").asString()).contains("#W1000");
        assertThat(Files.readString(ws.resolve("datasets/promoted.jsonl"))).contains("needs-review").doesNotContain("jane.doe");
        String id = first;
        assertThatThrownBy(() -> promoter.promote("default", "test", id, "../escape.jsonl", null, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> promoter.promote("default", "test", id, "datasets/x.yaml", null, List.of())).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> promoter.promote("other", "test", id, "datasets/promoted.jsonl", null, List.of())).isInstanceOf(IllegalArgumentException.class);

        // Every label, calibration and promotion is in the audit chain, and the chain is intact.
        assertThat(audit.recent("default", 200)).extracting(m -> m.action()).contains("label.put", "calibration.labels",
                "calibration.recheck", "dataset.promote", "review.enqueue");
        assertThat(audit.verify("default")).isNull();
    }
}
