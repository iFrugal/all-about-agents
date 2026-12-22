---
type: Flow
title: "Eval experiment and release gate"
description: "Run a config against a target, score it, compare with a baseline, and gate a release."
tags: [flow, eval]
---

`agents run config.yaml` (or `POST /api/v1/runs`): `Runner` runs each case and trial against the [Target](../interfaces/target.md), applies the [scorers](../interfaces/scorer.md), stores the result in `ResultStore`, and meters usage. `agents compare` and `agents gate` compare with a pinned baseline using Fisher's exact test; the gate exits 1 on a significant regression, a comparison that is [inconclusive](canary-drift.md) because of errors, an injection breach or an injection check that could not run, or an uncalibrated gating judge.

A config or dataset that cannot be read is refused with 400 before anything runs.
The message has the file name and the line, and for a value of the wrong type the name of the field, but never the value, because it may come from the environment.

# Usage
Every count is made once.
An eval run adds one run and its case runs; a call to an agent from outside an eval adds one agent call.
`AgentRuntime` meters the tokens and cost of every call to a platform agent, including failed and repeated calls.
The run's own totals include those too, except for calls that timed out (see [Target](../interfaces/target.md)).
For such targets (`Target.usageCounted()`, also conversations with them and stored traces of them) the eval run therefore adds no tokens; for every other target it adds what the responses report.
`agents.limits.case-runs-per-day` limits case runs and agent calls together: an eval checks all of its cases before it starts, and a call from outside checks one.
Days recorded before migration `V21` keep their old counts, in which agent calls were part of the runs and case runs.
