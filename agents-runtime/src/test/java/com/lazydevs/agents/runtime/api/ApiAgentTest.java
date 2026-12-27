package com.lazydevs.agents.runtime.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;

import com.lazydevs.agents.eval.json.Json;
import com.lazydevs.agents.eval.security.EgressGuard;
import com.lazydevs.agents.eval.security.OutputSanitizer;
import com.lazydevs.agents.eval.security.SecretRedactor;
import com.lazydevs.agents.runtime.api.ApiAgent.Failure;
import com.lazydevs.agents.runtime.limit.InMemoryLlmRateLimiter;
import com.lazydevs.agents.runtime.limit.RateLimitedModelClient;
import com.lazydevs.agents.runtime.model.ModelClient;
import com.lazydevs.agents.runtime.model.ModelException;
import com.lazydevs.agents.runtime.model.ModelException.Kind;
import com.lazydevs.agents.runtime.model.ScriptedModel;
import com.lazydevs.agents.runtime.router.ModelRouter;
import com.lazydevs.agents.runtime.router.ModelRouter.Attempt;
import com.lazydevs.agents.runtime.router.RouteSpec;

class ApiAgentTest {

    static Failure failure(String... modelAndOutcome) {
        return Failure.of(Stream.of(modelAndOutcome).map(a -> new Attempt(a.split(" ")[0], a.split(" ")[1], 0, "x")).toList());
    }

    static ApiAgent agent(ModelRouter router) {
        var spec = new ApiAgentSpec("a", "1", null, null, RouteSpec.of("p:a"), null, null, null, null, null, null);
        return new ApiAgent(spec, router, k -> null, new OutputSanitizer(new EgressGuard(List.of(), false, false), SecretRedactor.global()));
    }

    @Test
    void theLastOutcomeOfEachModelSaysWhyACallFailed() {
        assertThat(failure()).isEqualTo(Failure.UNAVAILABLE);
        assertThat(failure("a rate_limited", "a rate_limited", "b rate_limited")).isEqualTo(Failure.RATE_LIMITED);
        assertThat(failure("a rate_limited", "a timeout")).isEqualTo(Failure.UNAVAILABLE);
        assertThat(failure("a rate_limited", "b unavailable", "a rate_limited")).isEqualTo(Failure.UNAVAILABLE);
        assertThat(failure("a unavailable", "b auth")).isEqualTo(Failure.UNAVAILABLE);
        // It waited for its turn, and then the provider refused the request: waiting again would not help.
        assertThat(failure("a rate_limited", "a auth")).isEqualTo(Failure.REJECTED);
        assertThat(failure("a rate_limited", "b rate_limited", "a content_filtered", "b bad_request")).isEqualTo(Failure.REJECTED);
        assertThat(failure("a bad_request")).isEqualTo(Failure.REJECTED);
    }

    /** What a call reports when it first waited for the platform's own limits and then failed with {@code kind}. */
    static ApiAgent.Result afterWaiting(Kind kind) {
        var limiter = new InMemoryLlmRateLimiter(List.of(), null, Duration.ofSeconds(5));
        // Long enough that a slow machine does not use most of it up before the call starts: waits under 100 ms are not reported.
        limiter.backoff("p:a", Duration.ofSeconds(1));
        ModelClient client = RateLimitedModelClient.wrap(new ScriptedModel("p:a", r -> { throw new ModelException(kind, "no"); }), limiter);
        return agent(new ModelRouter(Map.of("p:a", client)::get, Clock.systemUTC(), Duration.ofSeconds(2)))
                .invoke(new ApiAgent.Request(null, null, "hi", null));
    }

    @Test
    void waitingForThePlatformsOwnLimitDoesNotHideWhyTheCallFailed() {
        var rejected = afterWaiting(Kind.AUTH);
        assertThat(rejected.trace().spans()).extracting(s -> String.valueOf(s.error())).anyMatch(e -> e.startsWith("rate_limited: waited"));
        assertThat(rejected.failure()).isEqualTo(Failure.REJECTED);
        assertThat(afterWaiting(Kind.UNAVAILABLE).failure()).isEqualTo(Failure.UNAVAILABLE);
        assertThat(afterWaiting(Kind.RATE_LIMITED).failure()).isEqualTo(Failure.RATE_LIMITED);
    }

    @Test
    void theRecordedRequestHoldsTheEarlierTurnsAndThenAlwaysAPrompt() {
        var turns = List.of(new ApiAgent.Turn("user", "One?"), new ApiAgent.Turn("assistant", "Two."));
        assertThat(new ApiAgent.Request(null, null, null, null, turns).toJson()).isEqualTo(Json.parse(
                "{\"prompt\":\"\",\"messages\":[{\"role\":\"user\",\"content\":\"One?\"},{\"role\":\"assistant\",\"content\":\"Two.\"}]}"));
        assertThat(new ApiAgent.Request("Be brief", Json.parse("{\"a\":1}"), "Go", null).toJson())
                .isEqualTo(Json.parse("{\"prompt\":\"Go\",\"data\":{\"a\":1},\"instructions\":\"Be brief\"}"));
    }

    @Test
    void aTurnWithoutContentIsRefused() {
        var agent = agent(new ModelRouter(Map.of()));
        assertThatThrownBy(() -> agent.invoke(new ApiAgent.Request(null, null, "hi", null, List.of(new ApiAgent.Turn("user", null)))))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("content");
    }
}
