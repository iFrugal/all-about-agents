---
type: Java Interface
title: "ModelClient"
description: "One model behind a provider: complete a request, or stream it to a DeltaSink."
resource: ../../../agents-runtime/src/main/java/com/lazydevs/agents/runtime/model/ModelClient.java
tags: [interface, llm]
---

`complete(ModelRequest)` returns a `ModelReply` (text, tool calls, usage with a cost that can be unknown). `stream(request, DeltaSink)` sends text as it arrives; the default sends the whole reply once. Failures are `ModelException` with a kind (rate limited, timeout, unavailable, content filter, auth) and an optional `retryAfter`.

Implemented by `SpringAiModelClient` in [agents-providers](../modules/agents-providers.md) and `ScriptedModel` for tests; wrapped by `RateLimitedModelClient` ([LlmRateLimiter](llm-rate-limiter.md)). Called through the [ModelRouter](model-router.md).
