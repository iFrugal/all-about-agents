---
type: Flow
title: "Live scoring (online evals)"
description: "A sample of each agent's production calls is scored in the background with its monitor's scorers."
tags: [flow, eval, production]
---

1. `PUT /agents/{name}/monitor` (editor) sets the rate (0 to 1), scorers, judge and pass mark. `OnlineEvals.put` refuses the `command` scorer, scorers that need an expected answer, and a judge scorer without a rubric or judge model.
2. `AgentRuntime` saves each production trace (API mode and agentic runs), then calls `OnlineEvals.observe`, which returns at once. A call that an eval made is marked `inEval` and never sampled: the eval scores it.
3. A call is scored when the monitor is on and `TraceStore.sampled(traceId, rate)` picks it. Scoring runs on a virtual thread; when `agents.online.max-in-flight` calls are already being scored, the call is skipped and counted, never queued.
4. `CaseScorer` scores the stored trace with the request as the case input, under the tenant's LLM limits and the judge cache. Like the judge of an eval, it waits up to `agents.llm.limits.eval-max-wait` for a rate limit, on its own thread and not the caller's, and it keeps its in-flight slot while it waits. The result goes to `MonitorStore` with the version and trace id.
5. `GET /agents/{name}/monitor` returns the monitor, a summary (pass rate, mean, mean per scorer, errors, skipped count for this agent) and the newest scores.

# Errors
A call that failed (a 429, an outage, a hook that refused it) and a call with a check that could not run (a judge that failed) have no verdict.
Their outcome is `error`, with the reason in `error` and no score.
The summary counts them in `errors`, and per scorer in `errorsByScorer`, and leaves them out of the pass rate and of every mean.
A reply that failed the output schema is an answer, and a bad one, so it is scored.

Interfaces: `MonitorStore` in [stores](../interfaces/stores.md). Related: [API-mode invoke](api-invoke.md), [eval experiment](eval-experiment.md).
