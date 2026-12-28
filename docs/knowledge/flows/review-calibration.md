---
type: Flow
title: "Human review and judge calibration"
description: "Judge verdicts are queued for people, and a judge may gate only after agreeing with their labels."
tags: [flow, eval, judge]
---

`ReviewService.enqueue` queues failures, borderline scores and a deterministic sample of the rest (`ReviewStore`). Reviewers label items (one label per reviewer). `calibrate` computes accuracy and Cohen's kappa against majority labels and records whether the judge can gate; with `AGENTS_REQUIRE_JUDGE_CALIBRATION` on, the [gate](eval-experiment.md) ignores uncalibrated judges.

# Scheduled judge checks
`JudgeChecks` (`JudgeCheckStore`) runs the recheck on a cron schedule, compares kappa with the calibration before it, and raises a JUDGE alert through `AlertSink` when it falls by more than `maxDrop` or the judge loses the right to gate.
When a check runs follows the same rules as for a [scheduled canary](canary-drift.md), because both use `CheckRunner`: first at the next cron time after it was created, turned on or given a new cron, once per cron time however it ends, never twice at once ("Run now" answers 409 meanwhile), and on one server.
A save without `webhookUrl` keeps the stored webhook, and an empty string removes it.

A judge call that failed or stayed rate limited, or a reply without a verdict, is an error and not a disagreement.
A recheck leaves errors out and counts them.
It measures nothing when more than 20% of the labeled items errored, or when the errors leave fewer verdicts than a judge needs to gate (`agents.calibration.min-items`).
Then no calibration is stored, no alert is raised, the judge keeps the right to gate that it had, and the check shows why in `lastError`.

# Reviewers
Items can be given to named reviewers (`POST /reviews/assign`, several per item).
`GET /reviews/agreement` measures how far reviewers agree with each other (pairwise kappa, Fleiss' kappa, disagreements).
Low agreement means that the labels a judge is calibrated against are themselves unreliable.
