---
type: Flow
title: "Agentic run"
description: "From POST /agents/{name}/runs to a finished run with a trace, live events and audit."
tags: [flow, harness]
---

1. `AgentRuntime.start` builds the agent once to validate it, records the run (`RunStatus.RUNNING`), opens its event buffer and audits it.
2. The run executes on a virtual thread inside `ScopedValue.where(LlmCallContext.TENANT, tenant)`.
3. `AgenticAgent` loops: [ModelRouter](../interfaces/model-router.md) call, then tool calls through `GuardedToolbox`. Streamed text passes `RedactingDeltaSink`; tool calls, results and steps are published to `RunEvents`.
3a. A `subagent_<name>` tool runs another agentic agent inside this run (`Subagent`): `AgenticAgent.CALLER` carries the caller's cancellation, scopes, depth and remaining budget; the subagent's limits are capped by it and its usage is added to the caller's. What the caller read from strangers stays untrusted in the subagent, and calling a subagent counts as the strongest side effect of anything below it, so handing work on never avoids an approval. Its trace is stored under its own name, marked as made by an eval when the caller's run was. `AgentRuntime` refuses cycles and nesting past 3 when it builds the agent.
4. A tool needing a person goes to the [approval flow](approval.md); the run shows `waiting_approval`.
5. It ends `ok`, `step_limit`, `budget`, `cancelled` or `failed`; usage is metered, the trace saved (its root span holds the task, redacted, so it can be promoted to a dataset case), a `finished` event published.

The agent is offered the tools that `agent.tools` lists: its own HTTP tools, and [platform tools](../interfaces/tool-provider.md), which include those of MCP servers.
An attached `knowledgeBase` always adds `kb_search`; `AgentDefinition` puts it in the list when it is missing, also for versions that were saved without it.

A run that waits for a rate limit stops waiting when it is cancelled.

6. Durable runs (`DurableRuns`): each server process has an owner id, stores the run's task and access groups with it, and heartbeats the runs it is executing (`agents.runs.agentic-heartbeat-ms`, default 30s). On startup and every tick, unfinished runs not reported for `agents.runs.agentic-stale-after` (default PT2M) are marked `interrupted`. `POST /agent-runs/{id}/restart` starts an interrupted run again from its task as a new run (audited `agent.restart`). Runs restart from the beginning; mid-run resume would need a durable executor (for example Temporal) behind `RunExecutor`.

Clients follow `GET /agent-runs/{id}/events` (SSE, `Last-Event-ID` resumes) or poll `GET /agent-runs/{id}`.
