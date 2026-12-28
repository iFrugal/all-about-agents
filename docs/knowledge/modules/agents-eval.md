---
type: Maven Module
title: "agents-eval"
description: "Eval engine without Spring: scorers, runner, drift, release gate, judge calibration and the security guards."
resource: ../../../agents-eval/src/main/java/com/lazydevs/agents/eval
tags: [module, eval, security]
---

# Holds
- Experiments: `ExperimentConfig` (YAML), `Dataset`, [Target](../interfaces/target.md), `Runner` (parallel cases and trials).
- [Scorers](../interfaces/scorer.md): exact, regex, JSON Schema, field match, numeric, similarity, tool calls, end state, budget, injection, LLM judge.
- Drift and gating: `RunComparison`, `FisherExact`, `DriftDetector` with `Attribution` (internal, judge, external), `ReleaseGate`.
- Judges: [JudgeGateway](../interfaces/judge-gateway.md), `CachingJudgeGateway`, `Agreement` (Cohen's kappa) for calibration.
- Security: `ToolGuard`, `GuardedToolbox`, `UntrustedContent`, `EgressGuard`, `SecretRedactor`, `PiiRedactor`, `OutputSanitizer`, `AuditLog`. See [security model](../decisions/security-model.md).
- `LlmCallContext`: the tenant of the current LLM call as a `ScopedValue`.
- `RateLimitWait`: how long model calls may wait for rate limits, and how long they did, also as a `ScopedValue`.

# Depends on
Nothing in the project. Every other Java module depends on it.
