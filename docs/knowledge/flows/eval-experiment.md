---
type: Flow
title: "Eval experiment and release gate"
description: "Run a config against a target, score it, compare with a baseline, and gate a release."
tags: [flow, eval]
---

`agents run config.yaml` (or `POST /api/v1/runs`): `Runner` runs each case and trial against the [Target](../interfaces/target.md), applies the [scorers](../interfaces/scorer.md), stores the result in `ResultStore`, and meters usage. `agents compare` and `agents gate` compare with a pinned baseline using Fisher's exact test; the gate exits 1 on a significant regression, a comparison that is [inconclusive](canary-drift.md) because of errors, an injection breach or an injection check that could not run, or an uncalibrated gating judge.

# Rate limits
The model calls of an eval (agents, judges and simulated users) wait up to `agents.llm.limits.eval-max-wait` each when their model is rate limited, because a slow eval that finishes is worth more than a fast one with errors.
`EvalService` sets that bound and the [router](../interfaces/model-router.md) keeps it.
Time spent waiting does not count toward the target's `timeoutSeconds`, but it is part of the latency of the case.
A case that gave up waiting is not repeated by the target's `retries`.
An errored case carries the reason from the agent's own trace, with the steps and tokens of the failed call (`TargetFailure`).

# Usage
Every count is made once.
An eval run adds one run and its case runs; a call to an agent from outside an eval adds one agent call.
`AgentRuntime` meters the tokens and cost of every call to a platform agent, including failed and repeated calls that no result shows.
For such targets (`Target.usageCounted()`, also conversations with them and stored traces of them) the eval run therefore adds no tokens; for every other target it adds what the responses report.
`agents.limits.case-runs-per-day` limits case runs and agent calls together: an eval checks all of its cases before it starts, and a call from outside checks one.
Days recorded before migration `V11` keep their old counts, in which agent calls were part of the runs and case runs.
