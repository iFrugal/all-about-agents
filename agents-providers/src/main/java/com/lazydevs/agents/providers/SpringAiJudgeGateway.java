package com.lazydevs.agents.providers;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Set;

import com.lazydevs.agents.eval.judge.JudgeGateway;
import com.lazydevs.agents.eval.judge.JudgeRequest;
import com.lazydevs.agents.eval.judge.JudgeResponse;
import com.lazydevs.agents.eval.judge.OfflineJudge;
import com.lazydevs.agents.runtime.limit.LlmRateLimiter;
import com.lazydevs.agents.runtime.limit.RateLimitedModelClient;
import com.lazydevs.agents.runtime.model.ChatMessage;
import com.lazydevs.agents.runtime.model.ModelRequest;
import com.lazydevs.agents.runtime.router.ModelRouter;
import com.lazydevs.agents.runtime.router.RouteSpec;

/**
 * Judge calls through Spring AI. The model id is pinned per request and the provider-reported model is
 * captured, so a judge that changes behind its name shows up in drift attribution. Judges and simulated users share the
 * rate limits with agents, and wait for them in the same way: each is a route with one model.
 */
public class SpringAiJudgeGateway implements JudgeGateway {

    private final ProviderRegistry providers;
    private final OfflineJudge offline = new OfflineJudge();
    private final ModelRouter router;

    public SpringAiJudgeGateway(ProviderRegistry providers) {
        this(providers, LlmRateLimiter.NONE, Duration.ofSeconds(10));
    }

    /** @param maxWait how long a call may wait for rate limits, unless an eval allows longer */
    public SpringAiJudgeGateway(ProviderRegistry providers, LlmRateLimiter limiter, Duration maxWait) {
        this.providers = providers;
        this.router = new ModelRouter(id -> RateLimitedModelClient.wrap(
                new SpringAiModelClient(id, id.substring(id.indexOf(':') + 1), providers.chatModel(id), providers.price(id)), limiter), Clock.systemUTC(), maxWait);
    }

    /** Judge provider names are the same as everywhere else: anthropic, openai, azure, or any configured one. */
    @Override
    public JudgeResponse complete(JudgeRequest req) {
        String provider = req.judge().provider() == null ? "offline" : req.judge().provider();
        if ("offline".equals(provider)) {
            return offline.complete(req);
        }
        String id = provider + ":" + req.judge().model();
        providers.chatModel(id); // Says what is wrong with an id or its configuration.
        // There is no other model to protect or to turn to, so no circuit breaker: every score that can be had counts.
        var route = new RouteSpec(List.of(), List.of(id), Integer.MAX_VALUE, null);
        var request = new ModelRequest(List.of(ChatMessage.system(req.system()), ChatMessage.user(req.prompt())), List.of(), null,
                req.judge().temperatureOrDefault(), req.judge().maxTokensOrDefault());
        try {
            var reply = router.route(route, request, Set.of(), null).reply();
            return new JudgeResponse(reply.text(), reply.reportedModel(), false, reply.usage());
        } catch (ModelRouter.AllFailed e) {
            throw new IllegalStateException(e.getMessage(), e);
        }
    }
}
