---
type: Flow
title: "Canary and drift attribution"
description: "Scheduled canaries rerun a config against a pinned baseline and label any drift internal, judge or external."
tags: [flow, drift]
---

`CanaryService` ticks every 30 seconds over enabled schedules of every tenant (`ScheduleStore`). Each due schedule runs the [experiment](eval-experiment.md), compares it with its baseline, and `DriftDetector` attributes a change: internal (our config or prompt changed), judge (the judge changed), or external (same config, the provider's model changed). `AlertSink` stores the alert and sends it to every `AlertChannel`.

# When a check runs
`CheckRunner` holds these rules, for canaries and for [scheduled judge checks](review-calibration.md) alike.
A schedule is due at the first cron time (UTC) after its last attempt, or after it was created, turned on or given a new cron if that was later (`counts_from`).
Editing anything else keeps both the last run and the next time.
A server that was down over one or more cron times runs the check once when it is back.
Each due check runs on a thread of its own, at most four at once, so a slow one does not hold up the others.
A check that is still running is not started again, and "Run now" on it answers 409.

`ScheduleStore.claim` records the attempt before the first model call.
An attempt therefore uses up its cron time however it ends, a failing check does not spend money again every 30 seconds, and of several servers only one runs it.
`lastRunAt`, `lastOutcome` and `lastError` (short, redacted) say when the last attempt started and how it ended, for scheduled checks and for "Run now" alike.
`STARTED` means that it is still running.
A check that is cut off by a stop of its server becomes `FAILED` with "the server stopped before the check finished" at once; it stores no run or measurement and sends no alert.
One whose server died is shown that way when the lock on it has run out.
Either way its cron time is used up, and the next one starts from the beginning.
"Run now" is audited as `schedule.run`.

The server that runs a check also holds a `JobLockStore` lock on it until the check ends.
The claim gives each cron time to one server; the lock keeps a check that takes longer than its cron interval, or one started with "Run now", from being started again on another server.
A cron time that comes meanwhile stays due and runs once the check has ended.
A server that is stopped gives its locks back, and the lock of one that died runs out after `agents.canary.lock-at-most` (2 hours), which should be longer than the slowest check.

A schedule is refused on save when its config or its baseline does not exist, or when its webhook could not receive an alert.
One that is only being turned off is saved in any case.

A webhook's address often contains a secret, so `GET /schedules` shows everyone only its scheme and host, as `https://hooks.example.com/***`.
A save without `webhookUrl`, or with that masked form, keeps the stored address, and an empty string removes it.

# Delivery
`AlertChannel.deliver` says how a delivery went, and the alert shows it: `SENT`, `REFUSED` (not allowed), `FAILED`, or `NONE` when the schedule has no webhook.
With several channels, the alert shows the worst result.
The webhook channel counts only a 2xx answer as sent.
It tries a network error or a 5xx answer again twice, for 20 seconds in all, and never stores the URL or the answer.
The hosts that may receive alerts are set in `AGENTS_ALERT_HOSTS` (`agents.alerts.allowed-hosts`), and [EgressGuard](../decisions/security-model.md) checks the URL both on save and on each delivery.
A custom channel needs only `send`; it can override `deliver` to report the result and `problem` to refuse a webhook on save.
A webhook is refused on save only when every channel names a problem with it.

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
