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

`alert` is true only for `DROPPED`.
A rise is shown wherever the comparison is, but it is not an alert, because an alert means that someone should look.
