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

# Conversations
A scripted user says the `scenario.turns` of the case in order: each is a string, or `{say, when?, otherwise?}` to wait for something the agent says.
Each turn, the agent is called with `{messages: [{role, content}]}`, the conversation so far.
An API-mode agent keeps nothing between calls, so its prompt is the newest message, and the earlier ones are the `messages` before it, as in `/invoke`, also for a raw-prompt agent.
An invoke takes at most 100 earlier messages, so such a conversation can have at most 51 turns.
An agentic agent gets the whole input as its task.
Any other target type gets the input as it is.

# Failed calls
A target that knows what a failed call used throws `TargetFailure` with that usage.
The run adds it to the case, together with the attempts before a successful retry.
A call that timed out reports nothing, so its tokens are missing from the run; for a platform agent they are still in the tenant's usage.

Used by the [eval experiment flow](../flows/eval-experiment.md).
