package com.lazydevs.agents.runtime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.runtime.agentic.AgentSpec;
import com.lazydevs.agents.runtime.agentic.AgenticAgent;
import com.lazydevs.agents.runtime.agentic.RunStatus;
import com.lazydevs.agents.runtime.agentic.Cancellation;
import com.lazydevs.agents.runtime.agentic.RunListener;
import com.lazydevs.agents.runtime.api.ApiAgent;
import com.lazydevs.agents.runtime.api.ApiAgentSpec;
import com.lazydevs.agents.runtime.kb.KbTool;
import com.lazydevs.agents.runtime.limit.InMemoryLlmRateLimiter;
import com.lazydevs.agents.runtime.limit.LimitRule;
import com.lazydevs.agents.runtime.limit.LlmRateLimiter;
import com.lazydevs.agents.runtime.model.DeltaSink;
import com.lazydevs.agents.runtime.model.ModelClient;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.RedactingDeltaSink;
import com.lazydevs.agents.runtime.model.RequestedCall;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import com.lazydevs.agents.runtime.router.ModelRouter;
import com.lazydevs.agents.runtime.router.RouteSpec;

/** Streaming model text through the router and agents, and LLM rate limits. */
class StreamingAndLimitsTest {

    /** A model that streams its reply in fixed chunks, and can fail after sending some. */
    static ModelClient chunked(String id, String text, int size, boolean failMidway) {
        return new ModelClient() {
            @Override public String id() { return id; }

            @Override public ModelReply complete(ModelRequest r) { return ModelReply.text(text); }

            @Override public ModelReply stream(ModelRequest r, DeltaSink sink) throws ModelException {
                for (int i = 0; i < text.length(); i += size) {
                    if (failMidway && i >= text.length() / 2) throw new ModelException(ModelException.Kind.UNAVAILABLE, "dropped");
                    sink.delta(text.substring(i, Math.min(text.length(), i + size)));
                }
                return new ModelReply(text, List.of(), new Usage(10, 5, 0), id, null);
            }
        };
    }

    static final class Recorder implements DeltaSink {
        final StringBuilder text = new StringBuilder();
        final List<String> restarts = new ArrayList<>();

        @Override public void delta(String t) { text.append(t); }

        @Override public void restart(String model, String reason) {
            restarts.add(model + ":" + reason);
            text.setLength(0);
        }
    }

    @Test
    void routerStreamsAndRestartsWhenAModelFailsMidReply() throws Exception {
        var router = new ModelRouter(Map.of("a", chunked("a", "first model reply that breaks", 4, true),
                "b", chunked("b", "second model reply", 3, false)));
        var rec = new Recorder();
        var routed = router.route(RouteSpec.of("a", "b"), new ModelRequest(List.of(), List.of(), null, null, null), Set.of(), null, rec);
        assertThat(routed.model()).isEqualTo("b");
        assertThat(rec.restarts).containsExactly("a:unavailable");
        assertThat(rec.text.toString()).isEqualTo("second model reply");
        assertThat(routed.reply().text()).isEqualTo("second model reply");
    }

    @Test
    void nonStreamingClientsSendTheWholeReplyOnce() throws Exception {
        var rec = new Recorder();
        ScriptedModel.of("m", r -> "all at once").stream(new ModelRequest(List.of(), List.of(), null, null, null), rec);
        assertThat(rec.text.toString()).isEqualTo("all at once");
    }

    @Test
    void secretsSplitAcrossChunksNeverLeaveTheStream() {
        String key = "sk-ant-api03-" + "abcdefghijklmnopqrstuvwxyz0123";
        String text = "Your key is " + key + " and your header is Bearer " + "A".repeat(30) + " ok done";
        for (int size : new int[] {1, 3, 7, 50}) {
            List<String> out = new ArrayList<>();
            var sink = new RedactingDeltaSink(out::add, SecretRedactor.global());
            for (int i = 0; i < text.length(); i += size) sink.delta(text.substring(i, Math.min(text.length(), i + size)));
            sink.flush();
            String all = String.join("", out);
            assertThat(all).as("chunk size %d", size).doesNotContain("abcdefghij").doesNotContain("AAAAAAAAAA").contains(SecretRedactor.MASK).endsWith("ok done");
            assertThat(out).allSatisfy(piece -> assertThat(piece).doesNotContain("sk-ant"));
        }
    }

    @Test
    void apiAgentStreamsAPreviewAndRestartsOnSchemaRepair() {
        var attempt = new AtomicInteger();
        var model = new ModelClient() {
            @Override public String id() { return "m"; }
            @Override public ModelReply complete(ModelRequest r) { throw new AssertionError("should stream"); }
            @Override public ModelReply stream(ModelRequest r, DeltaSink sink) {
                String t = attempt.incrementAndGet() == 1 ? "not json at all" : "{\"category\":\"refund\",\"summary\":\"ok\"}";
                sink.delta(t);
                return ModelReply.text(t);
            }
        };
        var spec = new ApiAgentSpec("triage", "1", "Classify.", Json.parse(HarnessTest.SCHEMA), RouteSpec.of("m"), null, null, 2, null, null, null);
        var rec = new Recorder();
        var res = new ApiAgent(spec, new ModelRouter(Map.of("m", model)), n -> null, HarnessTest.SANITIZER)
                .invoke(new ApiAgent.Request(null, null, "Classify", Set.of()), rec);
        assertThat(res.valid()).isTrue();
        assertThat(rec.restarts).hasSize(1);
        assertThat(rec.text.toString()).isEqualTo("{\"category\":\"refund\",\"summary\":\"ok\"}");
    }

    @Test
    void agenticRunReportsStepsTextToolsAndResultToItsListener() {
        var step = new AtomicInteger();
        var model = new ScriptedModel("m", r -> step.incrementAndGet() == 1
                ? new ModelReply(null, List.of(new RequestedCall("c1", KbTool.NAME, Json.parse("{\"query\":\"refunds\"}"))), new Usage(10, 2, 0), "m", null)
                : new ModelReply("Refunds take 5 business days.", List.of(), new Usage(10, 2, 0), "m", null));
        List<String> events = Collections.synchronizedList(new ArrayList<>());
        var listener = new RunListener() {
            @Override public void step(int s) { events.add("step " + s); }
            @Override public void delta(String t) { events.add("text " + t); }
            @Override public void modelDone(String m, int calls) { events.add("model " + m + " " + calls); }
            @Override public void toolCall(String tool, tools.jackson.databind.JsonNode args) { events.add("call " + tool); }
            @Override public void toolResult(String tool, boolean ok, String decision) { events.add("result " + tool + " " + decision); }
            @Override public void finished(RunStatus status, String answer) { events.add("finished " + status.value()); }
        };
        var run = new AgenticAgent(new AgentSpec("a", "1", "x", RouteSpec.of("m"), null, List.of(KbTool.NAME), null, 4, null, null, null),
                new ModelRouter(Map.of("m", model)), () -> HarnessTest.toolbox(HarnessTest.kb(), new ArrayList<>()), HarnessTest.SANITIZER)
                .run("refunds?", new Cancellation(), Set.of(), listener);
        assertThat(run.status()).isEqualTo(RunStatus.OK);
        assertThat(events).containsSubsequence("step 1", "model m 1", "call kb_search", "result kb_search allowed", "step 2",
                "model m 0", "finished ok");
        assertThat(String.join("", events.stream().filter(e -> e.startsWith("text ")).map(e -> e.substring(5)).toList()))
                .isEqualTo("Refunds take 5 business days.");
    }

    // ---- rate limits ------------------------------------------------------------------------------

    static final class FakeClock {
        final AtomicLong nanos = new AtomicLong(1_000_000_000L);

        void advance(Duration d) {
            nanos.addAndGet(d.toNanos());
        }
    }

    static InMemoryLlmRateLimiter limiter(FakeClock clock, LimitRule tenant, LimitRule... rules) throws Exception {
        var c = InMemoryLlmRateLimiter.class.getDeclaredConstructor(List.class, LimitRule.class, Duration.class, java.util.function.LongSupplier.class);
        c.setAccessible(true);
        return c.newInstance(List.of(rules), tenant, Duration.ZERO, (java.util.function.LongSupplier) clock.nanos::get);
    }

    static ModelException.Kind refused(LlmRateLimiter l, String model, String tenant, long tokens) {
        try {
            l.acquire(model, tenant, tokens).close();
            return null;
        } catch (ModelException e) {
            return e.kind();
        }
    }

    @Test
    void requestsPerMinuteRefillOverTime() throws Exception {
        var clock = new FakeClock();
        var l = limiter(clock, null, new LimitRule("azure", null, 2, null, null));
        assertThat(refused(l, "azure:gpt-4o", null, 10)).isNull();
        assertThat(refused(l, "azure:gpt-4o-mini", null, 10)).isNull();
        assertThat(refused(l, "azure:gpt-4o", null, 10)).isEqualTo(ModelException.Kind.RATE_LIMITED);
        assertThat(refused(l, "openai:gpt-5", null, 10)).as("other providers are not limited").isNull();
        clock.advance(Duration.ofSeconds(30));
        assertThat(refused(l, "azure:gpt-4o", null, 10)).as("one request refilled in 30s").isNull();
        assertThat(refused(l, "azure:gpt-4o", null, 10)).isEqualTo(ModelException.Kind.RATE_LIMITED);
    }

    @Test
    void tokensPerMinuteCountRealUsageAndModelRulesStack() throws Exception {
        var clock = new FakeClock();
        var l = limiter(clock, null, new LimitRule("azure", null, null, 10_000L, null), new LimitRule("azure", "gpt-4o", null, 1_000L, null));
        try (var p = l.acquire("azure:gpt-4o", null, 500)) {
            p.used(1_000); // used twice the estimate: the model's bucket is now empty
        }
        assertThat(refused(l, "azure:gpt-4o", null, 100)).isEqualTo(ModelException.Kind.RATE_LIMITED);
        assertThat(refused(l, "azure:gpt-4o-mini", null, 5_000)).as("only the provider rule applies to other deployments").isNull();
        clock.advance(Duration.ofSeconds(12)); // 200 tokens back for gpt-4o
        assertThat(refused(l, "azure:gpt-4o", null, 150)).isNull();
    }

    @Test
    void tenantsHaveTheirOwnLimit() throws Exception {
        var l = limiter(new FakeClock(), new LimitRule(null, null, 1, null, null));
        assertThat(refused(l, "azure:gpt-4o", "acme", 1)).isNull();
        assertThat(refused(l, "azure:gpt-4o", "acme", 1)).isEqualTo(ModelException.Kind.RATE_LIMITED);
        assertThat(refused(l, "anthropic:claude", "globex", 1)).isNull();
        assertThat(refused(l, "azure:gpt-4o", null, 1)).as("calls with no tenant bound").isNull();
    }

    @Test
    void callsInFlightAreCappedAndReleased() throws Exception {
        var l = limiter(new FakeClock(), null, new LimitRule("azure", "gpt-4o", null, null, 1));
        var first = l.acquire("azure:gpt-4o", null, 1);
        assertThat(refused(l, "azure:gpt-4o", null, 1)).isEqualTo(ModelException.Kind.RATE_LIMITED);
        first.close();
        first.close(); // closing twice releases once
        assertThat(refused(l, "azure:gpt-4o", null, 1)).isNull();
    }

    @Test
    void aProvider429HoldsCallsUntilRetryAfter() throws Exception {
        var clock = new FakeClock();
        var l = limiter(clock, null);
        l.backoff("azure:gpt-4o", Duration.ofSeconds(20));
        assertThat(refused(l, "azure:gpt-4o", null, 1)).isEqualTo(ModelException.Kind.RATE_LIMITED);
        assertThat(refused(l, "azure:gpt-4o-mini", null, 1)).isNull();
        clock.advance(Duration.ofSeconds(21));
        assertThat(refused(l, "azure:gpt-4o", null, 1)).isNull();
    }

    @Test
    void aCallWaitsForRoomWithinMaxWait() throws Exception {
        var l = new InMemoryLlmRateLimiter(List.of(new LimitRule("p", null, 60, null, null)), null, Duration.ofSeconds(3));
        for (int i = 0; i < 60; i++) l.acquire("p:m", null, 1).close();
        long start = System.nanoTime();
        l.acquire("p:m", null, 1).close(); // 60/min refills one a second, so this waits most of a second
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isBetween(Duration.ofMillis(300), Duration.ofSeconds(3));
        var tight = new InMemoryLlmRateLimiter(List.of(new LimitRule("p", null, 1, null, null)), null, Duration.ofMillis(100));
        tight.acquire("p:m", null, 1).close();
        assertThatThrownBy(() -> tight.acquire("p:m", null, 1)).isInstanceOf(ModelException.class).hasMessageContaining("try again later");
    }

    @Test
    void routerFallsBackWhenAModelIsRateLimited() throws Exception {
        var limited = new ModelClient() {
            @Override public String id() { return "a"; }
            @Override public ModelReply complete(ModelRequest r) throws ModelException {
                throw new ModelException(ModelException.Kind.RATE_LIMITED, "rate limited before calling a");
            }
        };
        var router = new ModelRouter(Map.of("a", limited, "b", ScriptedModel.of("b", r -> "ok")));
        var routed = router.route(RouteSpec.of("a", "b"), new ModelRequest(List.of(), List.of(), null, null, null), Set.of(), null);
        assertThat(routed.model()).isEqualTo("b");
        assertThat(routed.attempts().get(0).outcome()).isEqualTo("rate_limited");
    }
}
