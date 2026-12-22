---
type: Java Class
title: "ModelRouter"
description: "Chooses a model by tag and input size and falls back in order on rate limits, timeouts and outages."
resource: ../../../agents-runtime/src/main/java/com/lazydevs/agents/runtime/router/ModelRouter.java
tags: [router, llm, resilience]
---

Rules from a `RouteSpec`; ordered fallback with circuit breakers. Content-filter and auth errors are never retried on another model. When a model fails after streaming some text, the router calls `DeltaSink.restart` before the next model starts, so a client discards the partial answer.

Used by `ApiAgent` and `AgenticAgent` in [agents-runtime](../modules/agents-runtime.md). Each attempt passes through the [LlmRateLimiter](llm-rate-limiter.md).
