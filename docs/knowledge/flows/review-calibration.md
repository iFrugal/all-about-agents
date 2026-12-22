---
type: Flow
title: "Human review and judge calibration"
description: "Judge verdicts are queued for people, and a judge may gate only after agreeing with their labels."
tags: [flow, eval, judge]
---

`ReviewService.enqueue` queues failures, borderline scores and a deterministic sample of the rest (`ReviewStore`). Reviewers label items (one label per reviewer). `calibrate` computes accuracy and Cohen's kappa against majority labels and records whether the judge can gate; with `AGENTS_REQUIRE_JUDGE_CALIBRATION` on, the [gate](eval-experiment.md) ignores uncalibrated judges.
