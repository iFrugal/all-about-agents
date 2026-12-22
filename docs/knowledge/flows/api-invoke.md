---
type: Flow
title: "API-mode invoke"
description: "One structured call: caller data in, schema-validated output out, optionally streamed."
tags: [flow, harness]
---

`POST /agents/{name}/invoke` with prompt, data and instructions. `ApiAgent` spotlights caller data and retrieved passages as untrusted, calls the [router](../interfaces/model-router.md), validates against the output schema, repairs once, and returns 422 if still invalid. `/invoke/stream` sends `text` events (redacted preview), `restart` on a fallback or repair, then one `result` event identical to `/invoke`. Every call is stored as a trace under source `agent-<name>`.

Failures: 422 means the model answered but the output failed its schema (or a hook refused it, `failure: hook_rejected`); 429, 503 and 502 mean no model answered (`rate_limited`, `unavailable`, `rejected`). Options: native structured output and reasoning effort are passed through `ModelRequest`; `promptMode: raw` skips the preamble and schema text and refuses data and retrieval; `messages` adds earlier user and assistant turns; [ApiAgentHook](../interfaces/api-agent-hook.md)s run before the first model call and on the parsed output, which is validated again.
