---
type: Flow
title: "Human review and judge calibration"
description: "Judge verdicts are queued for people, and a judge may gate only after agreeing with their labels."
tags: [flow, eval, judge]
---

`ReviewService.enqueue` queues failures, borderline scores and a deterministic sample of the rest (`ReviewStore`). Reviewers label items (one label per reviewer). `calibrate` computes accuracy and Cohen's kappa against majority labels and records whether the judge can gate; with `AGENTS_REQUIRE_JUDGE_CALIBRATION` on, the [gate](eval-experiment.md) ignores uncalibrated judges.

Scheduled: `JudgeChecks` (V16 `JudgeCheckStore`) runs the recheck on a cron schedule under a `JobLockStore` lock, compares kappa with the calibration before it, and raises a JUDGE alert through `AlertSink` when it falls by more than `maxDrop` or the judge loses the right to gate.

Reviewers: items can be given to named reviewers (`POST /reviews/assign`, several per item). `GET /reviews/agreement` measures how far reviewers agree with each other (pairwise kappa, Fleiss' kappa, disagreements); low agreement means the labels a judge is calibrated against are themselves unreliable.
