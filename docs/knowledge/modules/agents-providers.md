---
type: Maven Module
title: "agents-providers"
description: "LLM providers through Spring AI: Azure OpenAI, OpenAI and compatible servers, Anthropic; judge gateway and rate limiter beans."
resource: ../../../agents-providers/src/main/java/com/lazydevs/agents/providers
tags: [module, llm, providers]
---

# Holds
- `ProviderRegistry` and `ModelCatalog`: model ids are `provider:model`; every client is wrapped in `RateLimitedModelClient`.
- `SpringAiModelClient`: the [ModelClient](../interfaces/model-client.md) over Spring AI chat and streaming models; maps 429, 401/403 and timeouts to `ModelException` kinds and reads `Retry-After`.
- `SpringAiJudgeGateway`: the LLM judge on any provider.
- `LlmLimitProperties` (`agents.llm.limits`) and the default [LlmRateLimiter](../interfaces/llm-rate-limiter.md) bean.

# Depends on
[agents-runtime](agents-runtime.md), Spring AI 2.1. See [any LLM provider](../decisions/any-llm-provider.md).
