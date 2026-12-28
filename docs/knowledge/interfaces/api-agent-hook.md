---
type: Interface
title: "ApiAgentHook"
description: "Server code that runs before and after an API-mode agent's model call, for agents that name it."
tags: [interface, harness, extension]
---

In `agents-runtime` (`com.lazydevs.agents.runtime.api`). Declare a bean; `ApiAgentHooks` in agents-server collects them by `name()`, and an agent runs the ones listed in `api.hooks`, in order. Saving an agent that names an unknown hook is refused.

- `before(ctx, messages)`: once, before the first model call. Returns the messages to send. `ctx.answer(output)` answers without a model call (still validated against the output schema).
- `after(ctx, output)`: on each reply that passes the reply schema (`api.replySchema`, else the output schema). `ctx.model()` and `ctx.usage()` say who answered and what it cost so far. The returned output is validated against the output schema, with no model repair.
- `ctx.models().call(messages, schema)`: an extra model call through the agent's route, rate limits and trace, at most `api.maxHookCalls` (default 2; the server ceiling is `agents.api.max-hook-calls`, default 20) per request. `call(messages, schema, CallOptions)` sets max tokens, temperature, effort, JSON mode, its own model list and a timeout for that call.
- A failed hook call throws `ModelCallFailed`: `failure()` is rate_limited, unavailable (down or timed out) or rejected (the provider refused it); `contentFiltered()` and `attempts()` give the detail. Caught, the hook carries on; uncaught, the request fails with that failure.
- `recover(ctx, text, parsed, errors)`: on a reply that failed the reply schema or was not JSON. A returned reply that meets the reply schema is used (then `after` runs); null leaves it to the next hook, then to a repair.
- Throw `Rejected` to refuse the request (422, `failure: hook_rejected`), or `ReplyRejected` to refuse the reply: it is sent to the model as a repair while repairs are left, then 422 with `failure: reply_rejected`.

Flow: [API-mode invoke](../flows/api-invoke.md).
