---
type: Flow
title: "Publish gate"
description: "A version goes live only after its eval suite passes the release gate on that version."
tags: [flow, release, eval]
---

1. `POST /agents/{name}/publish` (editor) names a saved version and an eval config whose target is this agent.
2. `PublishService` pins the config to that version, runs the experiment, and checks that the run's stamp names the same version.
3. `ReleaseGate` decides: pass rate, gating scorers, no injection breach, and no significant drop against the optional baseline.
4. Pass: a `publish` entry is added to `ReleaseStore` and the version is live. Fail: 409 with the reasons; nothing changes.
5. `AgentCatalog.callable` serves the named version, else the live one, else the newest saved one (or refuses when `agents.publish.required`). MCP lists only callable versions.
6. Rollback (editor) returns to a version that was published before; force-publish (admin) needs a reason. Every outcome is audited.

The gate decides only on a complete run, so a publish that is cut off publishes nothing.
`agent.publish.start` is audited before the run, and `agent.publish`, `agent.publish.blocked` or `agent.publish.failed` after it; a start without one of these was cut off by its server and has to be started again.

Interfaces: `ReleaseStore` in [stores](../interfaces/stores.md). Related: [eval experiment and release gate](eval-experiment.md).
