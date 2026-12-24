---
type: Maven Module
title: "agents-api"
description: "Platform contracts: store interfaces, agent definitions, tool and alert SPIs, and contract test suites in a test-jar."
resource: ../../../agents-api/src/main/java/com/lazydevs/agents/api
tags: [module, contracts]
---

# Holds
- [Stores](../interfaces/stores.md): results, traces, agents, agent runs, approvals, knowledge bases, usage, audit, API keys, review, schedules, retention.
- `AgentDefinition` (API or agentic, with HTTP tool contracts and knowledge base settings).
- [ToolProvider](../interfaces/tool-provider.md) and `AlertChannel` SPIs; `KbSourceFactory`, `KbIndexFactory`; [HealthCheck](../interfaces/health-check.md).
- Test-jar: one `*StoreContract` per store, run by every implementation.

# Depends on
[agents-eval](agents-eval.md), [agents-runtime](agents-runtime.md). No Spring (ArchUnit).
