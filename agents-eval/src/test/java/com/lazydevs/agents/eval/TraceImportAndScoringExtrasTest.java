package com.lazydevs.agents.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.otel.OtelTraceMapper;
import com.lazydevs.agents.eval.run.Summaries;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;

class TraceImportAndScoringExtrasTest {

    static final String OTLP = """
            {"resourceSpans":[{"resource":{"attributes":[{"key":"agents.agent_version","value":{"stringValue":"shop-bot@2.0"}}]},
             "scopeSpans":[{"spans":[
              {"traceId":"t1","spanId":"a","name":"invoke_agent shop","startTimeUnixNano":"1000000000","endTimeUnixNano":"3000000000",
               "attributes":[{"key":"gen_ai.operation.name","value":{"stringValue":"invoke_agent"}},{"key":"agents.case_id","value":{"stringValue":"case-7"}},
                             {"key":"agents.end_state","value":{"stringValue":"{\\"orders\\":{\\"#W1\\":{\\"status\\":\\"cancelled\\"}}}"}}]},
              {"traceId":"t1","spanId":"b","parentSpanId":"a","name":"chat","startTimeUnixNano":"1100000000","endTimeUnixNano":"1500000000",
               "attributes":[{"key":"gen_ai.operation.name","value":{"stringValue":"chat"}},{"key":"gen_ai.request.model","value":{"stringValue":"gpt-x"}},
                             {"key":"gen_ai.response.model","value":{"stringValue":"gpt-x-2026-11-01"}},{"key":"gen_ai.usage.input_tokens","value":{"intValue":"120"}},
                             {"key":"gen_ai.usage.output_tokens","value":{"intValue":"30"}},
                             {"key":"gen_ai.output.messages","value":{"stringValue":"[{\\"role\\":\\"assistant\\",\\"parts\\":[{\\"type\\":\\"text\\",\\"content\\":\\"Order #W1 is cancelled.\\"}]}]"}}]},
              {"traceId":"t1","spanId":"c","parentSpanId":"a","name":"execute_tool cancel","startTimeUnixNano":"1600000000","endTimeUnixNano":"1700000000",
               "attributes":[{"key":"gen_ai.operation.name","value":{"stringValue":"execute_tool"}},{"key":"gen_ai.tool.name","value":{"stringValue":"cancel_pending_order"}},
                             {"key":"gen_ai.tool.call.arguments","value":{"stringValue":"{\\"order_id\\":\\"#W1\\"}"}}]}
             ]}]}]}
            """;

    @Test
    void otelGenAiSpansBecomeAScorableTrace() {
        var mapped = new OtelTraceMapper().map(Json.parse(OTLP));
        assertThat(mapped).hasSize(1);
        var t = mapped.get(0).trace();
        assertThat(t.caseId()).isEqualTo("case-7");
        assertThat(t.targetVersion()).isEqualTo("shop-bot@2.0");
        assertThat(t.output().asString()).isEqualTo("Order #W1 is cancelled.");
        assertThat(t.toolCalls()).hasSize(1);
        assertThat(t.toolCalls().get(0).arguments().path("order_id").asString()).isEqualTo("#W1");
        assertThat(t.model().reported()).isEqualTo("gpt-x-2026-11-01");
        assertThat(t.usage().inputTokens()).isEqualTo(120);
        assertThat(t.latencyMs()).isEqualTo(2000);
        // The same scorers run on it with no change.
        var reg = ScorerRegistry.withBuiltins();
        var ctx = new ScorerContext(new OfflineJudge(), JudgeSpec.OFFLINE);
        var traj = reg.get("tool_calls").score(TestData.evalCase("case-7", null, null), t,
                Json.parse("{\"calls\":[{\"name\":\"cancel_pending_order\",\"args\":{\"order_id\":\"#W1\"}}]}"), null, ctx);
        assertThat(traj.passed()).isTrue();
        var end = reg.get("end_state").score(TestData.evalCase("case-7", null, null), t,
                Json.parse("{\"orders\":{\"#W1\":{\"status\":\"cancelled\"}}}"), null, ctx);
        assertThat(end.passed()).isTrue();
    }

    @Test
    void similarityMetrics() {
        var reg = ScorerRegistry.withBuiltins();
        var ctx = new ScorerContext(new OfflineJudge(), JudgeSpec.OFFLINE);
        var t = TestData.trace(Json.text("The refund goes to your Visa card."), List.of(), null);
        var r = reg.get("similarity").score(TestData.evalCase("c", null, null), t, Json.text("Your refund goes to the Visa card"), null, ctx);
        assertThat(r.value()).isBetween(0.6, 1.0);
        var lev = reg.get("similarity").score(TestData.evalCase("c", null, null), TestData.trace(Json.text("kitten"), List.of(), null),
                Json.text("sitting"), Json.parse("{\"metric\":\"levenshtein\",\"threshold\":0.5}"), ctx);
        assertThat(lev.value()).isCloseTo(1 - 3.0 / 7, org.assertj.core.data.Offset.offset(1e-9));
    }

    @Test
    void customCodeRefusesToRunWithoutASandbox() {
        var reg = ScorerRegistry.withBuiltins();
        var ctx = new ScorerContext(new OfflineJudge(), JudgeSpec.OFFLINE);
        var r = reg.get("command").score(TestData.evalCase("c", null, null), TestData.trace(Json.text("x"), List.of(), null), null,
                Json.parse("{\"command\":[\"python3\",\"score.py\"]}"), ctx);
        if (!"1".equals(System.getenv("AGENTS_ALLOW_UNSANDBOXED"))) {
            assertThat(r.label()).isEqualTo("error");
            assertThat(r.reason()).contains("sandbox");
        }
    }

    @Test
    void wilsonIntervalIsSane() {
        double[] ci = Summaries.wilson(172, 175);
        assertThat(ci[0]).isBetween(0.94, 0.96);
        assertThat(ci[1]).isBetween(0.99, 1.0);
        double[] zero = Summaries.wilson(0, 10);
        assertThat(zero[0]).isEqualTo(0.0);
        assertThat(zero[1]).isBetween(0.25, 0.32);
    }
}
