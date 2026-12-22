---
type: Flow
title: "Agentic run"
description: "From POST /agents/{name}/runs to a finished run with a trace, live events and audit."
tags: [flow, harness]
---

1. `AgentRuntime.start` builds the agent once to validate it, records the run (`RunStatus.RUNNING`), opens its event buffer and audits it.
2. The run executes on a virtual thread inside `ScopedValue.where(LlmCallContext.TENANT, tenant)`.
3. `AgenticAgent` loops: [ModelRouter](../interfaces/model-router.md) call, then tool calls through `GuardedToolbox`. Streamed text passes `RedactingDeltaSink`; tool calls, results and steps are published to `RunEvents`.
4. A tool needing a person goes to the [approval flow](approval.md); the run shows `waiting_approval`.
5. It ends `ok`, `step_limit`, `budget`, `cancelled` or `failed`; usage is metered, the trace saved (its root span holds the task, redacted, so it can be promoted to a dataset case), a `finished` event published.

A run that waits for a rate limit stops waiting when it is cancelled.

Clients follow `GET /agent-runs/{id}/events` (SSE, `Last-Event-ID` resumes) or poll `GET /agent-runs/{id}`.
