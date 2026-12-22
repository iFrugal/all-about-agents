---
type: Java Interface
title: "Scorer"
description: "Scores one case result; scorers are registered by type and configured in the experiment YAML."
resource: ../../../agents-eval/src/main/java/com/lazydevs/agents/eval/scoring/Scorer.java
tags: [interface, eval, scoring]
---

Built in: exact, contains, regex, JSON Schema, field match, numeric, similarity, tool call, end state, budget, command, injection, and `llm_judge` through the [JudgeGateway](judge-gateway.md). `ScorerRegistry` maps types to implementations.

Judge ensembles: `llm_judge` takes `judges: [{provider, model}, ...]` and `combine: majority | mean | all` (default majority; a tie fails). Each judge scores the same prompt; a judge that errors is left out, and fewer than half answering is an error. The score records each judge's verdict and the agreement. Calibration keys an ensemble by all its judge ids, so changing a member asks for fresh calibration. The injection scorer separates resisted, blocked and breached; the gate blocks on any breach.
