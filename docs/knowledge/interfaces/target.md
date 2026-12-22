---
type: Java Interface
title: "Target"
description: "What an experiment calls for each case: an HTTP agent, a platform agent, or a conversation."
resource: ../../../agents-eval/src/main/java/com/lazydevs/agents/eval/target/Target.java
tags: [interface, eval]
---

`TargetFactory` builds targets from `TargetSpec`; `HttpTarget` calls an external agent, the server's `AgentTarget` runs a platform agent, `ConversationTarget` drives a multi-turn conversation with a `UserSimulator` (scripted or LLM). Returns a `TargetResponse` with output and trace for the [scorers](scorer.md). `Target.usageCounted()` says that the platform already meters the target's calls as they are made, see [eval experiment](../flows/eval-experiment.md).

# Platform agents
```yaml
target: {type: agent, options: {agent: triage, version: '2', groups: [support]}}
```
`version` defaults to the newest one.
`groups` are the knowledge access groups the agent is called with, as in `/invoke` and `/runs`; without them, limited passages stay hidden.
The agent spec inside a conversation target takes the same options.

Used by the [eval experiment flow](../flows/eval-experiment.md).
