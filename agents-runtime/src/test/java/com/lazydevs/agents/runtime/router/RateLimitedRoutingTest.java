package com.lazydevs.agents.runtime.router;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import com.lazydevs.agents.eval.limit.LlmCallContext;
import com.lazydevs.agents.eval.limit.RateLimitWait;
import com.lazydevs.agents.eval.model.Usage;
import com.lazydevs.agents.eval.security.EgressGuard;
import com.lazydevs.agents.eval.security.GuardedToolbox;
import com.lazydevs.agents.eval.security.OutputSanitizer;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.eval.security.ToolGuard;
import com.lazydevs.agents.runtime.agentic.AgentSpec;
import com.lazydevs.agents.runtime.agentic.AgenticAgent;
import com.lazydevs.agents.runtime.agentic.Cancellation;
import com.lazydevs.agents.runtime.agentic.RunStatus;
import com.lazydevs.agents.runtime.limit.InMemoryLlmRateLimiter;
import com.lazydevs.agents.runtime.limit.LimitRule;
import com.lazydevs.agents.runtime.limit.LlmRateLimiter;
import com.lazydevs.agents.runtime.limit.RateLimitedModelClient;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.DeltaSink;
import com.lazydevs.agents.runtime.model.ModelClient;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelException.Kind;
import com.lazydevs.agents.runtime.model.ModelReply;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.model.ScriptedModel;

/** What the router does when models are rate limited, on a clock that only moves when the router waits. */
@Timeout(30)
class RateLimitedRoutingTest {

    static final ModelRequest HI = new ModelRequest(List.of(ChatMessage.user("hi")), List.of(), null, null, null);

    /** Time passes only in sleeps. */
    static final class Time extends Clock {
        Duration passed = Duration.ZERO;

        void sleep(Duration d) {
            passed = passed.plus(d);
        }

        @Override public Instant instant() { return Instant.parse("2026-12-23T10:00:00Z").plus(passed); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId z) { return this; }
    }

    final Time time = new Time();
    final Map<String, ModelClient> models = new LinkedHashMap<>();
    /** When models were called, since the start. */
    final List<Duration> calls = new ArrayList<>();

    ModelRouter router(Duration maxWait) {
        return new ModelRouter(models::get, time, maxWait, () -> time.passed.toNanos(), time::sleep);
    }

    interface Script {
        ModelReply answer(int call) throws ModelException;
    }

    AtomicInteger model(String id, Script s) {
        var n = new AtomicInteger();
        models.put(id, new ScriptedModel(id, r -> {
            calls.add(time.passed);
            return s.answer(n.incrementAndGet());
        }));
        return n;
    }

    static ModelException limited(Duration retryAfter) {
        return new ModelException(Kind.RATE_LIMITED, "HTTP 429: exceeded request rate limit", retryAfter);
    }

    static ModelReply fail(ModelException e) throws ModelException {
        throw e;
    }

    ModelRouter.Routed route(ModelRouter r, String... route) throws ModelRouter.AllFailed {
        return r.route(RouteSpec.of(route), HI, Set.of(), null);
    }

    ModelRouter.AllFailed failure(ModelRouter r, String... route) {
        return catchThrowableOfType(ModelRouter.AllFailed.class, () -> route(r, route));
    }

    @Test
    void rateLimitsNeverOpenTheBreaker() throws Exception {
        var n = model("a", c -> c <= 10 ? fail(limited(Duration.ofSeconds(60))) : ModelReply.text("ok"));
        var r = router(Duration.ofSeconds(5));
        for (int i = 0; i < 10; i++) assertThat(failure(r, "a").attempts()).extracting(ModelRouter.Attempt::outcome).containsExactly("rate_limited");
        assertThat(route(r, "a").reply().text()).isEqualTo("ok");
        assertThat(n).hasValue(11);
    }

    @Test
    void realFailuresOpenTheBreakerAndCallersMistakesDoNot() throws Exception {
        for (Kind k : List.of(Kind.TIMEOUT, Kind.UNAVAILABLE)) {
            String id = "down-" + k;
            var n = model(id, c -> fail(new ModelException(k, "no answer")));
            var r = router(Duration.ofSeconds(5));
            for (int i = 0; i < 5; i++) failure(r, id);
            assertThat(n).as(id).hasValue(3);
            assertThat(failure(r, id)).hasMessageContaining("every model in the route failed").hasMessageContaining(id + ": circuit_open")
                    .hasMessageContaining(k.name().toLowerCase());
        }
        var crashing = model("crash", c -> { throw new IllegalStateException("bug in the client"); });
        var r = router(Duration.ofSeconds(5));
        for (int i = 0; i < 5; i++) failure(r, "crash");
        assertThat(crashing).hasValue(3);
        for (Kind k : List.of(Kind.BAD_REQUEST, Kind.CONTENT_FILTERED)) {
            var n = model("bad-" + k, c -> fail(new ModelException(k, "refused")));
            for (int i = 0; i < 5; i++) failure(r, "bad-" + k);
            assertThat(n).as("one caller's bad request must not block the model for others").hasValue(5);
        }
        assertThat(time.passed).as("none of these is worth waiting for").isZero();
    }

    @Test
    void anotherModelIsTriedAtOnce() throws Exception {
        model("a", c -> fail(limited(Duration.ofSeconds(3))));
        model("b", c -> ModelReply.text("from b"));
        var routed = route(router(Duration.ofSeconds(10)), "a", "b");
        assertThat(routed.model()).isEqualTo("b");
        assertThat(routed.attempts()).extracting(ModelRouter.Attempt::outcome).containsExactly("rate_limited", "ok");
        assertThat(time.passed).isZero();
    }

    @Test
    void anotherModelIsTriedAtOnceWhenThePlatformsOwnLimitIsReached() throws Exception {
        var limiter = new InMemoryLlmRateLimiter(List.of(new LimitRule("p", null, null, null, 1)), null, Duration.ofSeconds(20));
        model("p:a", c -> ModelReply.text("from a"));
        model("q:b", c -> ModelReply.text("from b"));
        models.replaceAll((id, m) -> RateLimitedModelClient.wrap(m, limiter));
        long start = System.nanoTime();
        try (var busy = limiter.acquire("p:a", null, 1)) {
            var routed = route(router(Duration.ofSeconds(20)), "p:a", "q:b");
            assertThat(routed.model()).isEqualTo("q:b");
            assertThat(routed.attempts().get(0).outcome()).isEqualTo("rate_limited");
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(10));
    }

    @Test
    void waitsForRetryAfterAndTriesTheSameModelAgain() throws Exception {
        model("a", c -> c == 1 ? fail(limited(Duration.ofSeconds(7))) : new ModelReply("ok", List.of(), new Usage(10, 2, 0), "a", null));
        var routed = route(router(Duration.ofSeconds(10)), "a");
        assertThat(calls.get(1)).as("not before the provider said, and not much later").isBetween(Duration.ofSeconds(7), Duration.ofSeconds(9));
        assertThat(routed.attempts()).extracting(ModelRouter.Attempt::outcome).containsExactly("rate_limited", "ok");
        assertThat(routed.attempts().get(0).error()).contains("exceeded request rate limit").contains("waited ").contains(" s before the next try");
        assertThat(routed.reply().usage().inputTokens()).isEqualTo(10);
    }

    @Test
    void theDefaultPauseGrowsAndTheTotalIsBounded() {
        model("a", c -> fail(limited(null)));
        var e = failure(router(Duration.ofSeconds(60)), "a");
        assertThat(time.passed).isEqualTo(Duration.ofSeconds(60));
        List<Long> gaps = new ArrayList<>();
        for (int i = 1; i < calls.size(); i++) gaps.add(calls.get(i).minus(calls.get(i - 1)).toMillis());
        // 1, 2, 4, 8, 16 seconds and then the rest, each with up to a fifth (at most a second) on top.
        assertThat(gaps).hasSize(6);
        for (int i = 0; i < 5; i++) assertThat(gaps.get(i)).isBetween(1000L << i, (1000L << i) + 1000);
        assertThat(e).hasMessageStartingWith("rate limited by a after waiting 60 s: HTTP 429");
        assertThat(e.attempts()).hasSize(7).allSatisfy(a -> assertThat(a.outcome()).isEqualTo("rate_limited"));
    }

    @Test
    void aRetryAfterBeyondTheBoundFailsAtOnceAndSaysSo() {
        var n = model("a", c -> fail(limited(Duration.ofSeconds(120))));
        assertThat(failure(router(Duration.ofSeconds(10)), "a")).hasMessageStartingWith("rate limited by a (it needs 120 s more, over the limit of 10 s)");
        assertThat(time.passed).isZero();
        assertThat(n).hasValue(1);
    }

    @Test
    void anEvalMayWaitLongerThanAProductCall() throws Exception {
        model("a", c -> c == 1 ? fail(limited(Duration.ofSeconds(120))) : ModelReply.text("ok"));
        var r = router(Duration.ofSeconds(10));
        var outer = RateLimitWait.upTo(Duration.ofMinutes(5));
        // As in an eval: the bound is set on one thread and the call is made on another.
        var task = outer.call(() -> LlmCallContext.propagate(() -> route(r, "a")));
        assertThat(task.call().reply().text()).isEqualTo("ok");
        assertThat(time.passed).isGreaterThanOrEqualTo(Duration.ofSeconds(120));
    }

    @Test
    void onlyRateLimitedModelsAreAskedAgain() throws Exception {
        var down = model("down", c -> fail(new ModelException(Kind.UNAVAILABLE, "503")));
        var busy = model("busy", c -> c < 3 ? fail(limited(Duration.ofSeconds(1))) : ModelReply.text("ok"));
        assertThat(route(router(Duration.ofSeconds(10)), "busy", "down").model()).isEqualTo("busy");
        assertThat(busy).hasValue(3);
        assertThat(down).hasValue(1);
    }

    @Test
    void aFailureThatIsNotRetryableEndsTheWaiting() {
        var n = model("a", c -> fail(c == 1 ? limited(Duration.ofSeconds(1)) : new ModelException(Kind.CONTENT_FILTERED, "filtered")));
        assertThat(failure(router(Duration.ofSeconds(60)), "a")).hasMessageContaining("CONTENT_FILTERED (not retried)");
        assertThat(n).hasValue(2);
    }

    @Test
    void aStreamThatWasCutOffByARateLimitStartsOver() throws Exception {
        var n = new AtomicInteger();
        models.put("a", new ModelClient() {
            @Override public String id() { return "a"; }
            @Override public ModelReply complete(ModelRequest r) { throw new AssertionError("should stream"); }
            @Override public ModelReply stream(ModelRequest r, DeltaSink sink) throws ModelException {
                switch (n.incrementAndGet()) {
                    case 1 -> throw limited(null);
                    case 2 -> { sink.delta("half an ans"); throw limited(null); }
                    default -> sink.delta("whole answer");
                }
                return ModelReply.text("whole answer");
            }
        });
        var text = new StringBuilder();
        List<String> restarts = new ArrayList<>();
        router(Duration.ofSeconds(60)).route(RouteSpec.of("a"), HI, Set.of(), null, new DeltaSink() {
            @Override public void delta(String t) { text.append(t); }
            @Override public void restart(String model, String reason) { restarts.add(model + ":" + reason); text.setLength(0); }
        });
        assertThat(restarts).as("only the attempt that had sent text").containsExactly("a:rate_limited");
        assertThat(text.toString()).isEqualTo("whole answer");
    }

    @Test
    void aStoppedRunStopsWaitingAndIsCancelled() throws Exception {
        var called = new CountDownLatch(1);
        var client = new ScriptedModel("a", r -> {
            called.countDown();
            throw limited(Duration.ofSeconds(60));
        });
        // Real time: the point is that it does not wait for the minute.
        var r = new ModelRouter(Map.of("a", (ModelClient) client)::get, Clock.systemUTC(), Duration.ofMinutes(5));
        var agent = new AgenticAgent(new AgentSpec("w", "1", "x", RouteSpec.of("a"), null, List.of(), null, 4, null, null, null), r,
                () -> new GuardedToolbox(new ToolGuard(List.of()), new com.lazydevs.agents.eval.security.UntrustedContent(),
                        com.lazydevs.agents.eval.security.ApprovalHandler.DENY_ALL, SecretRedactor.global(), null),
                new OutputSanitizer(new EgressGuard(List.of(), false, false), SecretRedactor.global()));
        var cancel = new Cancellation();
        var done = new AtomicReference<AgenticAgent.Run>();
        Thread t = Thread.ofVirtual().start(() -> done.set(agent.run("work", cancel)));
        assertThat(called.await(10, TimeUnit.SECONDS)).isTrue();
        cancel.cancel();
        assertThat(t.join(Duration.ofSeconds(10))).isTrue();
        assertThat(done.get().status()).isEqualTo(RunStatus.CANCELLED);
        assertThat(done.get().trace().error()).contains("stopped while a was rate limited");
    }

    @Test
    void anInterruptedCallStopsWaiting() throws Exception {
        var limiter = new InMemoryLlmRateLimiter(List.of(new LimitRule("p", null, null, null, 1)), null, Duration.ofMinutes(5));
        var client = RateLimitedModelClient.wrap(ScriptedModel.of("p:a", r -> "ok"), limiter);
        var r = new ModelRouter(Map.of("p:a", client)::get, Clock.systemUTC(), Duration.ofMinutes(5));
        var failed = new AtomicReference<Exception>();
        try (var busy = limiter.acquire("p:a", null, 1)) {
            Thread t = Thread.ofVirtual().start(() -> {
                try {
                    route(r, "p:a");
                } catch (ModelRouter.AllFailed e) {
                    failed.set(e);
                }
            });
            t.interrupt(); // What a timeout of an eval case does.
            assertThat(t.join(Duration.ofSeconds(10))).isTrue();
        }
        assertThat(failed.get()).hasMessageContaining("stopped while p:a was rate limited");
    }

    @Test
    void waitingForTheOnlyModelLeftShowsInTheAttempts() throws Exception {
        var limiter = new InMemoryLlmRateLimiter(List.of(new LimitRule("p", null, 120, null, null)), null, Duration.ofSeconds(10));
        for (int i = 0; i < 120; i++) limiter.acquire("p:a", null, 1).close();
        var client = RateLimitedModelClient.wrap(ScriptedModel.of("p:a", r -> "ok"), limiter);
        var routed = route(new ModelRouter(Map.of("p:a", client)::get, Clock.systemUTC(), Duration.ofSeconds(10)), "p:a");
        assertThat(routed.attempts()).extracting(ModelRouter.Attempt::outcome).containsExactly("rate_limited", "ok");
        assertThat(routed.attempts().get(0).error()).contains("waited ").contains("for room");
    }

    @Test
    void aTenantOverItsLimitHoldsNothingThatOthersNeed() throws Exception {
        // One slot at the provider; "acme" has used up its requests and waits for the next, up to a minute.
        var limiter = new InMemoryLlmRateLimiter(List.of(new LimitRule("p", null, null, null, 1)), new LimitRule(null, null, 1, null, null), Duration.ZERO);
        limiter.acquire("p:a", "acme", 1).close();
        var waiting = Thread.ofVirtual().start(() -> {
            try {
                limiter.acquire("p:a", "acme", 1, Duration.ofMinutes(2)).close();
            } catch (ModelException e) {
                // Interrupted below.
            }
        });
        for (int i = 0; i < 1000 && waiting.getState() != Thread.State.TIMED_WAITING; i++) Thread.sleep(5);
        assertThat(waiting.getState()).isEqualTo(Thread.State.TIMED_WAITING);
        limiter.acquire("p:a", "globex", 1).close();
        waiting.interrupt();
        assertThat(waiting.join(Duration.ofSeconds(10))).isTrue();
    }

    @Test
    void aModelAtItsLimitHoldsNoSlotOfItsProvider() throws Exception {
        var limiter = new InMemoryLlmRateLimiter(List.of(new LimitRule("p", null, null, null, 2), new LimitRule("p", "a", null, null, 1)), null, Duration.ZERO);
        LlmRateLimiter.Permit first = limiter.acquire("p:a", null, 1);
        var waiting = Thread.ofVirtual().start(() -> {
            try {
                limiter.acquire("p:a", null, 1, Duration.ofMinutes(2)).close();
            } catch (ModelException e) {
                throw new AssertionError(e);
            }
        });
        for (int i = 0; i < 1000 && waiting.getState() != Thread.State.TIMED_WAITING; i++) Thread.sleep(5);
        limiter.acquire("p:b", null, 1).close();
        first.close();
        assertThat(waiting.join(Duration.ofSeconds(10))).as("the slot is handed on").isTrue();
    }

    @Test
    void aRefusedCallCostsNoTokens() throws Exception {
        var limiter = new InMemoryLlmRateLimiter(List.of(new LimitRule("p", null, null, 1_000L, null)), null, Duration.ZERO);
        var n = new AtomicInteger();
        var client = RateLimitedModelClient.wrap(new ScriptedModel("p:a", r -> {
            n.incrementAndGet();
            throw limited(Duration.ZERO);
        }), limiter);
        var request = new ModelRequest(List.of(ChatMessage.user("hi")), List.of(), null, null, 900);
        for (int i = 0; i < 5; i++) catchThrowableOfType(ModelException.class, () -> client.complete(request));
        assertThat(n).as("the token budget still has room").hasValue(5);
    }
}
