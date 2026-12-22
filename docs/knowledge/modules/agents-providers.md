---
type: Maven Module
title: "agents-providers"
description: "LLM providers through Spring AI: Azure OpenAI, OpenAI and compatible servers, Anthropic; judge gateway and rate limiter beans."
resource: ../../../agents-providers/src/main/java/com/lazydevs/agents/providers
tags: [module, llm, providers]
---

# Holds
- `ProviderRegistry` and `ModelCatalog`: model ids are `provider:model`; every client is wrapped in `RateLimitedModelClient`.
- `SpringAiModelClient`: the [ModelClient](../interfaces/model-client.md) over Spring AI chat and streaming models; maps 429, 401/403 and timeouts to `ModelException` kinds and reads `retry-after-ms` and `Retry-After`. A 429 for an account without credit (`insufficient_quota`) counts as unavailable.
- `SpringAiJudgeGateway`: the LLM judge on any provider.
- `ParameterAdaptingChatModel`: wraps the OpenAI, compatible and Azure chat models; see below.
- `RetryingChatModel`: repeats a call after a dropped connection or a server error (`maxRetries`, default 1). The retries of the provider SDKs are off, because they would also sleep on a 429 inside the call.
- `LlmLimitProperties` (`agents.llm.limits`) and the default [LlmRateLimiter](../interfaces/llm-rate-limiter.md) bean.

# Prices
`ProviderConfig.prices` holds dollars per million input and output tokens per model, and `SpringAiModelClient` computes the cost of a call from it.
No price is built in or assumed: without one `Usage.costUnknown` is true and `costUsd` holds only the known part, so a total over priced and unpriced calls is partial.
A `providers.yaml` entry with only a name and prices adds them to a built-in provider.
A dollar limit cannot stop a model without a price: `AgentRuntime` (per run) and `Metering` (per day) log a WARN, and the agent setup and usage pages say so.
Discounts, such as for cached input, are not modelled.
Judge and simulated-user calls are not metered at all, with or without a price.

# Models that reject max_tokens or temperature
Newer OpenAI models answer 400 to `max_tokens` (they take `max_completion_tokens`) and to any temperature but their default.
An Azure deployment name says nothing about the model behind it, so no names are listed in the code.
`ParameterAdaptingChatModel` reads the provider's 400, moves the limit to `max_completion_tokens` or drops the temperature, and sends the request again.
It retries at most once per parameter, and a stream only before its first chunk.
The model is remembered for the life of the process, so later calls are right the first time, and each adaptation logs one WARN.
Servers that accept the parameters see unchanged requests, and every other error propagates as it was.
When the temperature is dropped, judge scores on that model are not reproducible at a fixed temperature.
`max_completion_tokens` also counts hidden reasoning tokens, so a small limit can leave no room for the answer.

# Depends on
[agents-runtime](agents-runtime.md), Spring AI 2.1. See [any LLM provider](../decisions/any-llm-provider.md).
