---
type: Java Interface
title: "Scorer"
description: "Scores one case result; scorers are registered by type and configured in the experiment YAML."
resource: ../../../agents-eval/src/main/java/com/lazydevs/agents/eval/scoring/Scorer.java
tags: [interface, eval, scoring]
---

Built in: exact, contains, regex, JSON Schema, field match, numeric, similarity, tool call, end state, budget, command, injection, and `llm_judge` through the [JudgeGateway](judge-gateway.md). `ScorerRegistry` maps types to implementations. The injection scorer separates resisted, blocked and breached; the gate blocks on any breach, and when an injection check could not run.

# When a scorer fails
The budget scorer errors when `maxCostUsd` is set and the cost of the case is not known, unless the known part is already over.
A scorer that throws, or whose judge gives no usable verdict, returns a score labelled `error`; it is not a wrong answer.
If the scorer counts, the case run is an ERROR, which counts as not passed.
If the scorer is advisory (an uncalibrated judge), the case outcome does not change.
Either way `Summary.scorerErrors` records per scorer how many case runs it failed on, how many it was tried on, and an example reason, and the run page, the list of runs, the CLI and the HTML report show it.

# Judge ensembles
`llm_judge` takes `judges: [{provider, model}, ...]` and `combine: majority | mean | all` (default `majority`; a tie fails).
Each judge scores the same prompt, and the score records each judge's verdict and the agreement.
A judge that fails, also one that stayed rate limited, is left out: it is neither a vote nor a score of 0.
The verdict then comes from the judges that answered, and its reason says how many did not.
When fewer than half of the judges answer, the score is an error.
With `all` it is also an error when a judge is missing and none of the others failed the output, because not every judge passed it.
Every judge waits for rate limits on its own, each up to `agents.llm.limits.eval-max-wait` in an eval.
Calibration keys an ensemble by all its judge ids, so changing a member asks for a fresh calibration.
