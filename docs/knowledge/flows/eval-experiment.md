---
type: Flow
title: "Eval experiment and release gate"
description: "Run a config against a target, score it, compare with a baseline, and gate a release."
tags: [flow, eval]
---

`agents run config.yaml` (or `POST /api/v1/runs`): `Runner` runs each case and trial against the [Target](../interfaces/target.md), applies the [scorers](../interfaces/scorer.md), stores the result in `ResultStore`, and meters usage. `agents compare` and `agents gate` compare with a pinned baseline using Fisher's exact test; the gate exits 1 on a significant regression, an injection breach, or an uncalibrated gating judge.

Resume: `POST /runs` goes through `EvalRuns`, which stores the run (`EvalRunStore`, V17), checkpoints each finished case trial under the execution's owner token and sends heartbeats. A failed run, or one with a stale heartbeat, can be claimed by `POST /runs/{id}/resume` (new token; the old execution's writes are refused) and `Runner` skips the checkpointed trials. The suite's config and dataset hashes must be unchanged.

Holdout: `EvalService.prepare` drops cases tagged `holdout` (`Dataset.withoutHoldout`, hash suffixed `-no-holdout`); `prepareForGate` keeps them, and is used by `/gate`, `PublishService` and the `gate` command. `ReleaseGate` fails when the holdout cases alone are below the experiment threshold.
