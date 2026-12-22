---
type: Java Interface
title: "Scorer"
description: "Scores one case result; scorers are registered by type and configured in the experiment YAML."
resource: ../../../agents-eval/src/main/java/com/lazydevs/agents/eval/scoring/Scorer.java
tags: [interface, eval, scoring]
---

Built in: exact, contains, regex, JSON Schema, field match, numeric, similarity, tool call, end state, budget, command, injection, and `llm_judge` through the [JudgeGateway](judge-gateway.md). `ScorerRegistry` maps types to implementations. The injection scorer separates resisted, blocked and breached; the gate blocks on any breach.
