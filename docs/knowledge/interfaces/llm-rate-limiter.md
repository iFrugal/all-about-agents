---
type: Java Interface
title: "LlmRateLimiter"
description: "Requests and tokens per minute, and calls in flight, per provider, model and tenant, for every LLM call."
resource: ../../../agents-runtime/src/main/java/com/lazydevs/agents/runtime/limit/LlmRateLimiter.java
tags: [interface, llm, limits]
---

`acquire(modelId, tenant, estimatedTokens)` returns a permit (report `used(tokens)`, then close); it waits up to `max-wait`, then refuses with a rate-limited `ModelException` so the [router](model-router.md) falls back. `backoff(modelId, retryAfter)` holds a model after a provider 429.

Default: `InMemoryLlmRateLimiter` (token buckets per scope, semaphores for in-flight calls), counting per server. Replace the bean to share counts across servers. Configured under `agents.llm.limits`. Covers agents, fallbacks, the judge and simulated users. See [virtual threads and explicit limits](../decisions/virtual-threads-and-limits.md).
