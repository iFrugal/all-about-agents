---
type: Flow
title: "Live scoring (online evals)"
description: "A sample of each agent's production calls is scored in the background with its monitor's scorers."
tags: [flow, eval, production]
---

1. `PUT /agents/{name}/monitor` (editor) sets the rate (0 to 1), scorers, judge and pass mark. `OnlineEvals.put` refuses the `command` scorer, scorers that need an expected answer, and a judge scorer without a rubric or judge model.
2. `AgentRuntime` saves each production trace (API mode and agentic runs), then calls `OnlineEvals.observe`, which returns at once.
3. A call is scored when the monitor is on and `TraceStore.sampled(traceId, rate)` picks it. Scoring runs on a virtual thread; when `agents.online.max-in-flight` calls are already being scored, the call is skipped and counted, never queued.
4. `CaseScorer` scores the stored trace with the request as the case input, under the tenant's LLM limits and the judge cache. The result goes to `MonitorStore` with the version and trace id.
5. `GET /agents/{name}/monitor` returns the monitor, a summary (pass rate, mean, mean per scorer, skipped count) and the newest scores.

Interfaces: `MonitorStore` in [stores](../interfaces/stores.md). Related: [API-mode invoke](api-invoke.md), [eval experiment](eval-experiment.md).
