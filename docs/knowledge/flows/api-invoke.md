---
type: Flow
title: "API-mode invoke"
description: "One structured call: caller data in, schema-validated output out, optionally streamed."
tags: [flow, harness]
---

`POST /agents/{name}/invoke` with prompt, data and instructions. `ApiAgent` spotlights caller data and retrieved passages as untrusted, calls the [router](../interfaces/model-router.md), validates against the output schema, repairs once, and returns 422 if still invalid. `/invoke/stream` sends `text` events (redacted preview), `restart` on a fallback or repair, then one `result` event identical to `/invoke`. Every call is stored as a trace under source `agent-<name>`.
