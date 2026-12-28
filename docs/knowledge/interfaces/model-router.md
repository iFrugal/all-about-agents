---
type: Java Class
title: "ModelRouter"
description: "Chooses a model by tag and input size and falls back in order on rate limits, timeouts and outages."
resource: ../../../agents-runtime/src/main/java/com/lazydevs/agents/runtime/router/ModelRouter.java
tags: [router, llm, resilience]
---

Rules from a `RouteSpec`; ordered fallback with circuit breakers.
Timeouts, outages, failed authentication and unexpected client errors count toward a breaker.
A rate limit does not, whether it is a provider 429 or the platform's own limit: the model is busy, not broken.
A bad request or filtered content does not either.
Content-filter and auth errors are never retried on another model.
When a model fails after streaming some text, the router calls `DeltaSink.restart` before the next attempt starts, so a client discards the partial answer.

# When models are rate limited
The next model in the route is tried at once.
When none can answer and at least one was rate limited, the router pauses and asks the rate-limited models again; other failed models are not asked again.
The pause is the provider's Retry-After, or 1, 2, 4 seconds and so on up to 30 s when that is longer, plus a little jitter.
All pauses of one call together stay within `max-wait`, or `eval-max-wait` inside an eval; a Retry-After beyond what is left fails at once.
`RateLimitWait` (a `ScopedValue` in [agents-eval](../modules/agents-eval.md)) carries that bound, adds up the time waited, and ends the wait when the run is cancelled or its thread interrupted.
Only the model call is repeated, never a tool call, and no permit is held during a pause.
The attempts in the trace name each wait, under the outcome `rate_limited`.
The final error says which model was rate limited and for how long the call waited, or the last failure of every model.

Used by `ApiAgent` and `AgenticAgent` in [agents-runtime](../modules/agents-runtime.md), and by the [judge gateway](judge-gateway.md) with a route of one model and no breaker. Each attempt passes through the [LlmRateLimiter](llm-rate-limiter.md).
