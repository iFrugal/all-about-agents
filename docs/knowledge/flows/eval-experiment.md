---
type: Flow
title: "Eval experiment and release gate"
description: "Run a config against a target, score it, compare with a baseline, and gate a release."
tags: [flow, eval]
---

`agents run config.yaml` (or `POST /api/v1/runs`): `Runner` runs each case and trial against the [Target](../interfaces/target.md), applies the [scorers](../interfaces/scorer.md), stores the result in `ResultStore`, and meters usage. `agents compare` and `agents gate` compare with a pinned baseline using Fisher's exact test; the gate exits 1 on a significant regression, a comparison that is [inconclusive](canary-drift.md) because of errors, an injection breach or an injection check that could not run, or an uncalibrated gating judge.
