---
type: Flow
title: "API-mode invoke"
description: "One structured call: caller data in, schema-validated output out, optionally streamed."
tags: [flow, harness]
---

`POST /agents/{name}/invoke` with prompt, data and instructions. `ApiAgent` spotlights caller data and retrieved passages as untrusted, calls the [router](../interfaces/model-router.md), validates against the output schema, repairs once, and returns 422 if still invalid. `/invoke/stream` sends `text` events (redacted preview), `restart` on a fallback or repair, then one `result` event identical to `/invoke`. Every call is stored as a trace under source `agent-<name>`.

An agent without an output schema (absent or `null`) accepts any reply and returns it as a JSON string.

The trace's root span holds the input as `{prompt, data, instructions}`, the shape an eval case gives an agent, with secrets and personal data removed like the rest of the trace.
`POST /traces/{id}/promote` copies it into a dataset case, so the case can run again.
A trace without a recorded input (stored by an older version, or imported without one) is refused with 400.
