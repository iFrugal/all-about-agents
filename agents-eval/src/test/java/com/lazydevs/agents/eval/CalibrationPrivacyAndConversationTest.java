package com.lazydevs.agents.eval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

import com.lazydevs.agents.eval.calibration.Agreement;
import com.lazydevs.agents.eval.calibration.Rescorer;
import com.lazydevs.agents.eval.config.JudgeSpec;
import com.lazydevs.agents.eval.config.ScorerSpec;
import com.lazydevs.agents.eval.conversation.ConversationTarget;
import com.lazydevs.agents.eval.conversation.Message;
import com.lazydevs.agents.eval.conversation.ScriptedUser;
import com.lazydevs.agents.eval.drift.DependencyDrift;
import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.eval.model.CaseResult;
import com.lazydevs.agents.eval.model.EvalCase;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.model.ModelInfo;
import com.lazydevs.agents.eval.model.ToolCall;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.privacy.PiiRedactor;
import com.lazydevs.agents.eval.run.Summaries;
import com.lazydevs.agents.eval.scoring.CaseScorer;
import com.lazydevs.agents.eval.scoring.ScorerContext;
import com.lazydevs.agents.eval.scoring.ScorerRegistry;
import com.lazydevs.agents.eval.target.TargetResponse;

class CalibrationPrivacyAndConversationTest {

    static final ScorerContext CTX = new ScorerContext(new OfflineJudge(), JudgeSpec.OFFLINE);

    static List<Agreement.Pair> pairs(int a, int b, int c, int d) {
        List<Agreement.Pair> out = new ArrayList<>();
        for (int i = 0; i < a; i++) out.add(new Agreement.Pair(true, true));
        for (int i = 0; i < b; i++) out.add(new Agreement.Pair(true, false));
        for (int i = 0; i < c; i++) out.add(new Agreement.Pair(false, true));
        for (int i = 0; i < d; i++) out.add(new Agreement.Pair(false, false));
        return out;
    }

    @Test
    void cohensKappaMatchesTheTextbookExample() {
        // 20 both yes, 5 judge-yes human-no, 10 judge-no human-yes, 15 both no: po 0.7, pe 0.5, kappa 0.4.
        var a = Agreement.of(pairs(20, 5, 10, 15));
        assertThat(a.n()).isEqualTo(50);
        assertThat(a.accuracy()).isCloseTo(0.7, Offset.offset(1e-9));
        assertThat(a.kappa()).isCloseTo(0.4, Offset.offset(1e-9));
        assertThat(a.canGate(0.7, 30)).isFalse();
        var good = Agreement.of(pairs(40, 2, 1, 17));
        assertThat(good.kappa()).isGreaterThan(0.85);
        assertThat(good.canGate(0.7, 30)).isTrue();
        assertThat(good.canGate(0.7, 100)).isFalse();
        // A judge that always says pass agrees 80% of the time here but has no skill beyond chance.
        assertThat(Agreement.of(pairs(40, 10, 0, 0)).kappa()).isCloseTo(0.0, Offset.offset(1e-9));
    }

    @Test
    void piiIsRedactedButOrderNumbersAndNonCardDigitsSurvive() {
        var r = PiiRedactor.all();
        String in = "Mail jane.doe@example.com or call +1 415-555-0134 about order #W1004. "
                + "Card 4111 1111 1111 1111, ref 1234567890123, SSN 123-45-6789, IBAN DE89 3704 0044 0532 0130 00, from 10.2.3.4.";
        String out = r.redact(in);
        assertThat(out).doesNotContain("jane.doe", "555-0134", "4111", "123-45-6789", "DE89", "10.2.3.4");
        assertThat(out).contains("[EMAIL]", "[PHONE]", "[CARD]", "[SSN]", "[IBAN]", "[IP]", "#W1004", "1234567890123");
        var node = r.redact(Json.parse("{\"user\":{\"email\":\"a@b.io\",\"tags\":[\"x@y.org\",3]}}"));
        assertThat(Json.canonical(node)).isEqualTo("{\"user\":{\"email\":\"[EMAIL]\",\"tags\":[\"[EMAIL]\",3]}}");
        assertThat(new PiiRedactor(Set.of(PiiRedactor.Kind.EMAIL)).redact("10.0.0.1 a@b.io")).isEqualTo("10.0.0.1 [EMAIL]");
    }

    @Test
    void scriptedConversationRunsMultipleTurnsAndKeepsEndState() throws Exception {
        // Toy agent: asks for the email, then cancels once it has it.
        var agent = (com.lazydevs.agents.eval.conversation.ConversationalAgent) history -> {
            String last = history.get(history.size() - 1).text();
            if (last.contains("@")) {
                var call = new ToolCall("cancel_pending_order", Json.parse("{\"order_id\":\"#W1\"}"), Json.text("ok"), ToolCall.ALLOWED, null);
                return new TargetResponse(Json.text("Done, #W1 is cancelled."), List.of(call),
                        Json.parse("{\"orders\":{\"#W1\":{\"status\":\"cancelled\"}}}"), new ModelInfo("m", "m-1", "fp"), new Usage(10, 5, 0.001),
                        List.of(), List.of());
            }
            return new TargetResponse(Json.text("Sure. What is the email on the account?"), List.of(), null, ModelInfo.UNKNOWN,
                    new Usage(8, 4, 0.001), List.of(), List.of());
        };
        var target = new ConversationTarget("bot@1", agent, new ScriptedUser());
        var input = Json.parse("""
                {"scenario":{"turns":[{"say":"Cancel my order #W1"},
                  {"say":"it is jane@example.com","when":"email","otherwise":"Please just cancel it"}]},"maxTurns":6}""");
        var c = new EvalCase("conv-1", input, Map.of(), List.of());
        var resp = target.invoke(c, 1);
        assertThat(resp.output().size()).isEqualTo(4);
        assertThat(resp.output().get(0).path("role").asString()).isEqualTo(Message.USER);
        assertThat(resp.output().get(3).path("text").asString()).contains("cancelled");
        assertThat(resp.toolCalls()).extracting(ToolCall::name).containsExactly("cancel_pending_order");
        assertThat(resp.endState().at("/orders/#W1/status").asString()).isEqualTo("cancelled");
        assertThat(resp.usage().inputTokens()).isEqualTo(18);
        assertThat(resp.spans()).hasSize(2);
        assertThat(resp.model().reported()).isEqualTo("m-1");

        // An agent that never asks gets nudged, and the nudge does not count as the scripted turn.
        var stubborn = (com.lazydevs.agents.eval.conversation.ConversationalAgent) h -> TargetResponse.ofOutput(Json.text("Let me check."));
        var resp2 = new ConversationTarget("bot@1", stubborn, new ScriptedUser()).invoke(c, 1);
        assertThat(resp2.output().size()).isEqualTo(12);
        assertThat(resp2.output().get(2).path("text").asString()).isEqualTo("Please just cancel it");
    }

    @Test
    void scriptedTurnsMayBePlainStrings() throws Exception {
        var agent = (com.lazydevs.agents.eval.conversation.ConversationalAgent) h -> TargetResponse.ofOutput(Json.text("Which one?"));
        var target = new ConversationTarget("bot@1", agent, new ScriptedUser());
        var c = new EvalCase("plain", Json.parse("{\"scenario\":{\"turns\":[\"Cancel my order\",{\"say\":\"The red one\"},\"Thanks\"]}}"), Map.of(), List.of());
        var out = target.invoke(c, 1).output();
        assertThat(out.valueStream().filter(m -> Message.USER.equals(m.path("role").asString())).map(m -> m.path("text").asString()).toList())
                .containsExactly("Cancel my order", "The red one", "Thanks");
        // A turn that says nothing is a mistake in the dataset, not an empty message.
        var typo = new EvalCase("typo", Json.parse("{\"scenario\":{\"turns\":[{\"text\":\"Cancel my order\"}]}}"), Map.of(), List.of());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> target.invoke(typo, 1)).hasMessageContaining("turn 1").hasMessageContaining("say");
    }

    @Test
    void advisoryScorerReportsButNeitherGatesNorCounts() {
        var specs = List.of(new ScorerSpec("match", "exact", 1.0, null, null),
                new ScorerSpec("judge", "contains", 1.0, true, null));
        var c = new EvalCase("c1", Json.text("q"), Map.of("match", Json.text("yes"), "judge", Json.text("nope")), List.of());
        var t = TestData.trace(Json.text("yes"), List.of(), null);
        var strict = new CaseScorer(ScorerRegistry.withBuiltins(), specs, 1.0, CTX).score(c, t);
        assertThat(strict.outcome()).isEqualTo(CaseResult.FAIL);
        var advisory = new CaseScorer(ScorerRegistry.withBuiltins(), specs, 1.0, CTX, Set.of("judge")).score(c, t);
        assertThat(advisory.outcome()).isEqualTo(CaseResult.PASS);
        assertThat(advisory.weightedScore()).isEqualTo(1.0);
        assertThat(advisory.scores().get("judge").passed()).isFalse();
        assertThat(advisory.scores().get("judge").metadata()).containsEntry("advisory", true);
    }

    static ExperimentResult run(String id, String stockResult) {
        List<CaseResult> rs = new ArrayList<>();
        var calls = List.of(new ToolCall("get_order", Json.parse("{\"order_id\":\"#W1\"}"), Json.parse("{\"status\":\"pending\"}"), ToolCall.ALLOWED, null),
                new ToolCall("check_stock", Json.parse("{\"sku\":\"A\"}"), Json.parse(stockResult), ToolCall.ALLOWED, null));
        var trace = new com.lazydevs.agents.eval.model.Trace("trace/v1", "c1", 1, "v", "ok", null, Json.text("yes"), calls, null,
                ModelInfo.UNKNOWN, Usage.ZERO, null, null, List.of(), List.of());
        rs.add(new CaseResult("c1", 1, List.of(), "pass", 1, null, Map.of(), trace));
        var stamp = EngineAndDriftTest.stamp("agent@1", "cfg", Set.of("m#fp"));
        return new ExperimentResult(id, "x", null, null, stamp, 1, 1, 0.8, rs, Summaries.of(rs));
    }

    @Test
    void dependencyDriftPointsAtTheToolWhoseResultsChanged() {
        var changes = DependencyDrift.compare(run("b", "{\"qty\":3}"), run("c", "{\"qty\":0}"));
        assertThat(changes).extracting(DependencyDrift.ToolChange::tool).containsExactly("check_stock", "get_order");
        assertThat(changes.get(0).changedResults()).isEqualTo(1);
        assertThat(changes.get(0).examples()).singleElement().asString().contains("\"sku\"");
        assertThat(changes.get(1).changedResults()).isZero();
    }

    @Test
    void rescoringStoredTracesNeedsNoAgentCall() {
        var source = run("b", "{\"qty\":3}");
        var specs = List.of(new ScorerSpec("match", "exact", 1.0, null, null));
        var re = Rescorer.rescore(source, id -> TestData.evalCase(id, "match", Json.text("no")), specs, 1.0, ScorerRegistry.withBuiltins(), CTX, "r1");
        assertThat(re.results()).hasSize(1);
        assertThat(re.results().get(0).outcome()).isEqualTo(CaseResult.FAIL);
        assertThat(re.stamp().configHash()).endsWith("+rescore");
        assertThat(re.results().get(0).trace()).isSameAs(source.results().get(0).trace());
    }
}
