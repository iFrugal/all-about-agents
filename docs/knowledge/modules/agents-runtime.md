---
type: Maven Module
title: "agents-runtime"
description: "Agent runtime without Spring: API-mode and agentic agents, model router, knowledge-base index, run executor, LLM rate limits."
resource: ../../../agents-runtime/src/main/java/com/lazydevs/agents/runtime
tags: [module, runtime, harness]
---

# Holds
- `ApiAgent`: one call, validated against an output schema with one repair round. See [API invoke flow](../flows/api-invoke.md).
- `AgenticAgent`: the tool loop with step, token and cost limits and cancellation; ends with a `RunStatus`. See [agentic run](../flows/agentic-run.md).
- [ModelClient](../interfaces/model-client.md) and [ModelRouter](../interfaces/model-router.md).
- [LlmRateLimiter](../interfaces/llm-rate-limiter.md) and `RateLimitedModelClient`.
- Knowledge base: `KbSource`, `Chunker`, `Bm25Index`, `Embedder`, `KbIndex` (BM25, vector, hybrid with RRF), `KbTool`.
- `RunExecutor` (`InProcessRunExecutor`, which reports `running()` so the server can heartbeat them) and telemetry (`TraceRecorder`, `OtlpExporter`).

# Depends on
[agents-eval](agents-eval.md).
