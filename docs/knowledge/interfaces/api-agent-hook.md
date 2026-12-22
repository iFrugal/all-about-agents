---
type: Interface
title: "ApiAgentHook"
description: "Server code that runs before and after an API-mode agent's model call, for agents that name it."
tags: [interface, harness, extension]
---

In `agents-runtime` (`com.lazydevs.agents.runtime.api`). Declare a bean; `ApiAgentHooks` in agents-server collects them by `name()`, and an agent runs the ones listed in `api.hooks`, in order. Saving an agent that names an unknown hook is refused.

- `before(ctx, messages)`: once, before the first model call. Returns the messages to send.
- `after(ctx, output)`: on the parsed output; the result is validated against the schema again.
- Throw `ApiAgentHook.Rejected` to refuse: 422 with `failure: hook_rejected`. The message goes to the caller.

Flow: [API-mode invoke](../flows/api-invoke.md).
