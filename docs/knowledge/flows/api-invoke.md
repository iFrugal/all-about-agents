---
type: Flow
title: "API-mode invoke"
description: "One structured call: caller data in, schema-validated output out, optionally streamed."
tags: [flow, harness]
---

`POST /agents/{name}/invoke` with prompt, data and instructions. `ApiAgent` spotlights caller data and retrieved passages as untrusted, calls the [router](../interfaces/model-router.md), validates against the output schema, repairs once, and returns 422 if still invalid. `/invoke/stream` sends `text` events (redacted preview), `restart` on a fallback or repair, then one `result` event identical to `/invoke`. Every call is stored as a trace under source `agent-<name>`. A call that an eval run made is marked `inEval`, so `GET /traces?inEval=false` and the Traces page show real use alone.

An agent without an output schema (absent or `null`) accepts any reply and returns it as a JSON string.

# Retrieval
The search query is the prompt followed by the caller's data as text, of which the first 2000 characters are used (`ApiAgent.MAX_QUERY_DATA`).
A fixed prompt such as "Triage this ticket" says nothing about the ticket, so the prompt alone would find the same passages every time.
The trace's retrieval span has the query that was used as its input.
A remote embedder therefore receives that part of the data too.

Passages limited to access groups are returned only when the call names one of their groups (`groups`).
When a knowledge base has limited passages and the call names none of their groups, `KbIndex.limitedFor` is true and the trace gets a `kb_access_limited` event.
The result says the same in `notices`, and an MCP `tools/call` in `_meta["com.lazydevs.agents/notices"]`.
The notice names the knowledge base, never a group, title or passage.
MCP has no `groups` argument, so an MCP client cannot claim a group.
An agentic run records the same event the first time `kb_search` is called.

The trace's root span holds the input as `{prompt, data, instructions}`, the shape an eval case gives an agent, with secrets and personal data removed like the rest of the trace.
`POST /traces/{id}/promote` copies it into a dataset case, so the case can run again.
A trace without a recorded input (stored by an older version, or imported without one) is refused with 400.
