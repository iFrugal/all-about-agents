---
type: Flow
title: "Canary and drift attribution"
description: "Scheduled canaries rerun a config against a pinned baseline and label any drift internal, judge or external."
tags: [flow, drift]
---

`CanaryService` ticks every 30 seconds over enabled schedules of every tenant (`ScheduleStore`). Each due schedule runs the [experiment](eval-experiment.md), compares it with its baseline, and `DriftDetector` attributes a change: internal (our config or prompt changed), judge (the judge changed), or external (same config, the provider's model changed). `AlertSink` stores the alert and sends it to every `AlertChannel`.

With several servers on one database, each due check is run by the server that takes its `JobLockStore` lock; the schedule is read again under the lock so a run that just finished elsewhere is not repeated.
