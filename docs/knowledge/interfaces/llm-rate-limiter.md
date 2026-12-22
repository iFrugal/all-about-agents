---
type: Java Interface
title: "LlmRateLimiter"
description: "Requests and tokens per minute, and calls in flight, per provider, model and tenant, for every LLM call."
resource: ../../../agents-runtime/src/main/java/com/lazydevs/agents/runtime/limit/LlmRateLimiter.java
tags: [interface, llm, limits]
---

`acquire(modelId, tenant, estimatedTokens[, maxWait])` returns a permit (report `used(tokens)`, then close); it waits up to the given or the configured maximum, then refuses with a rate-limited `ModelException`.
`backoff(modelId, retryAfter)` holds a model after a provider 429, for one second when the provider did not say how long and for at most five minutes.
The [router](model-router.md) passes a wait of zero while another model could answer, and decides about waiting and trying again.

Default: `InMemoryLlmRateLimiter` (token buckets per scope, a count of in-flight calls), counting per server.
A call takes all it needs at once or nothing, so while it waits for one limit it holds no slot or budget that other models or tenants could use.
Waiting calls are not served in order of arrival.
A call that the provider refused with 429 gives its tokens back.
Replace the bean to share counts across servers.
Configured under `agents.llm.limits`: `max-wait` (`AGENTS_LLM_MAX_WAIT`, default 10 s) bounds the total wait of one model call, and `eval-max-wait` (`AGENTS_LLM_EVAL_MAX_WAIT`, default 5 min) does so inside evals.
Covers agents, fallbacks, the judge and simulated users.
See [virtual threads and explicit limits](../decisions/virtual-threads-and-limits.md).
