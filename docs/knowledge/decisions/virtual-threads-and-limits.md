---
type: Decision
title: "Virtual threads with explicit limits"
description: "Web requests, agent runs and evals run on virtual threads; the database pool and LLM limits are the explicit bounds."
tags: [decision, concurrency]
---

Virtual threads remove the thread pool as an implicit limit, so the real limits are configured: the Hikari pool (`AGENTS_DB_POOL_SIZE`, default 10) and the [LLM rate limiter](../interfaces/llm-rate-limiter.md) (`AGENTS_LLM_MAX_CONCURRENT`, default 64 calls in flight per provider, plus per-minute budgets). The tenant travels in a `ScopedValue`, propagated explicitly into executor threads.
