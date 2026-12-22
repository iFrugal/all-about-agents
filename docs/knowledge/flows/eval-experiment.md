---
type: Flow
title: "Eval experiment and release gate"
description: "Run a config against a target, score it, compare with a baseline, and gate a release."
tags: [flow, eval]
---

`agents run config.yaml` (or `POST /api/v1/runs`): `Runner` runs each case and trial against the [Target](../interfaces/target.md), applies the [scorers](../interfaces/scorer.md), stores the result in `ResultStore`, and meters usage. `agents compare` and `agents gate` compare with a pinned baseline using Fisher's exact test; the gate exits 1 on a significant regression, a comparison that is [inconclusive](canary-drift.md) because of errors, an injection breach or an injection check that could not run, or an uncalibrated gating judge.

A config or dataset that cannot be read is refused with 400 before anything runs.
The message has the file name and the line, and for a value of the wrong type the name of the field, but never the value, because it may come from the environment.

# Rate limits
The model calls of an eval (agents, judges and simulated users) wait up to `agents.llm.limits.eval-max-wait` each when their model is rate limited, because a slow eval that finishes is worth more than a fast one with errors.
`EvalService` sets that bound and the [router](../interfaces/model-router.md) keeps it.
Time spent waiting counts neither toward the target's `timeoutSeconds` nor toward the latency of the case.
The trace records it apart as `waitedMs`, so a latency limit judges the agent and not the quota.
A case that gave up waiting is not repeated by the target's `retries`.
An errored case carries the reason from the agent's own trace, with the steps and tokens of the failed call (`TargetFailure`).

# Resume
`POST /runs` goes through `EvalRuns`, which stores the run (`EvalRunStore`, `V17`), checkpoints each finished case trial under the execution's owner token and sends heartbeats.
A failed run, or one with a stale heartbeat, can be claimed by `POST /runs/{id}/resume`.
The resume gets a new token, so the writes of the old execution are refused, and `Runner` skips the checkpointed trials.
The hashes of the suite's config and dataset must be unchanged.

# Notes and overrides
People can comment on a case run or mark it passed or failed with a reason (`ResultNoteStore`), also one that errored.
Overrides are a layer beside the scored run: only `passRateWithOverrides` of `GET /experiments/{id}/notes` applies them.
The summary, the release gate, `/compare` and the scheduled checks all use the scored results on both sides.
A new run never has overrides, so applying them to a baseline would show a drop or a rise that is not there.
To accept a case for good, fix its expectation or its scorer.

# Usage
Every count is made once.
An eval run adds one run and its case runs; a call to an agent from outside an eval adds one agent call.
`AgentRuntime` meters the tokens and cost of every call to a platform agent, including failed and repeated calls.
The run's own totals include those too, except for calls that timed out (see [Target](../interfaces/target.md)).
For such targets (`Target.usageCounted()`, also conversations with them and stored traces of them) the eval run therefore adds no tokens; for every other target it adds what the responses report.
`agents.limits.case-runs-per-day` limits case runs and agent calls together: an eval checks all of its cases before it starts, and a call from outside checks one.
Days recorded before migration `V21` keep their old counts, in which agent calls were part of the runs and case runs.
