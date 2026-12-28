---
type: Java Interface
title: "JudgeGateway"
description: "Runs an LLM judge prompt; agent output is passed as untrusted data, and verdicts are cached."
resource: ../../../agents-eval/src/main/java/com/lazydevs/agents/eval/judge/JudgeGateway.java
tags: [interface, eval, judge]
---

`SpringAiJudgeGateway` (any provider, rate limited per tenant, waits for rate limits like an agent through the [router](model-router.md)), `OfflineJudge` for the demo, `CachingJudgeGateway` with `JudgeCache`. A judge may gate a release only after [calibration](../flows/review-calibration.md) against human labels.
