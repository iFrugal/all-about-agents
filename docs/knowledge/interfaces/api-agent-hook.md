---
type: Interface
title: "ApiAgentHook"
description: "Server code that runs before and after an API-mode agent's model call, for agents that name it."
tags: [interface, harness, extension]
---

In `agents-runtime` (`com.lazydevs.agents.runtime.api`). Declare a bean; `ApiAgentHooks` in agents-server collects them by `name()`, and an agent runs the ones listed in `api.hooks`, in order. Saving an agent that names an unknown hook is refused.

- `before(ctx, messages)`: once, before the first model call. Returns the messages to send. `ctx.answer(output)` answers without a model call (still validated against the output schema).
- `after(ctx, output)`: on each reply that passes the reply schema (`api.replySchema`, else the output schema). `ctx.model()` and `ctx.usage()` say who answered and what it cost so far. The returned output is validated against the output schema, with no model repair.
- `ctx.models().call(messages, schema)`: an extra model call through the agent's route, rate limits and trace, at most `api.maxHookCalls` (default 2) per request.
- Throw `Rejected` to refuse the request (422, `failure: hook_rejected`), or `ReplyRejected` to refuse the reply: it is sent to the model as a repair while repairs are left, then 422 with `failure: reply_rejected`.

Flow: [API-mode invoke](../flows/api-invoke.md).
