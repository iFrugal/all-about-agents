---
type: Flow
title: "Canary and drift attribution"
description: "Scheduled canaries rerun a config against a pinned baseline and label any drift internal, judge or external."
tags: [flow, drift]
---

`CanaryService` ticks every 30 seconds over enabled schedules of every tenant (`ScheduleStore`). Each due schedule runs the [experiment](eval-experiment.md), compares it with its baseline, and `DriftDetector` attributes a change: internal (our config or prompt changed), judge (the judge changed), or external (same config, the provider's model changed). `AlertSink` stores the alert and sends it to every `AlertChannel`.

# Verdicts
`DriftDetector` compares two runs with a two-sided test and returns a verdict, which `/compare`, a check run by hand, the CLI and the HTML report all show.

| Verdict | Meaning | Scheduled check | `agents canary` | Release gate |
|---|---|---|---|---|
| `NONE` | No move beyond noise | No alert | Exit 0 | Passes |
| `DROPPED` | A significant drop | Stores and sends an alert | Exit 1 | Blocks |
| `IMPROVED` | A significant rise | No alert | Exit 0 | Passes |
| `INCONCLUSIVE` | Too many case runs errored to tell | Stores and sends an alert without a cause | Exit 1 | Blocks |

`alert` is true only for `DROPPED`.
A rise is shown wherever the comparison is, but it is not an alert, because an alert means that someone should look.

# Errored case runs
A case run that errored (the agent failed or timed out, or a scorer that counts failed) says nothing about quality.
It is left out of the test and of the cases that got worse, and counted per side in the report, the headline and the UI.
The check is `INCONCLUSIVE` when more than 20% of the shared case runs on either side errored, or when nothing is left to compare (`DriftDetector.Settings.maxErrorShare`).
The [release gate](eval-experiment.md) also repeats the test with errors counted as not passed and blocks on a significant drop, so leaving errors out never lets a release through that would have been blocked.
