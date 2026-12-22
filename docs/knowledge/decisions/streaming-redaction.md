---
type: Decision
title: "Streaming with redaction"
description: "Streamed text is redacted before it leaves the server, holding back a few words so a secret split across chunks never leaks."
tags: [decision, streaming, security]
---

`RedactingDeltaSink` keeps the last words and emits only text whose redaction is stable; on a fallback the client gets a `restart` event. Live run events are buffered per run so SSE clients can resume with `Last-Event-ID`. See [agentic run](../flows/agentic-run.md) and [API invoke](../flows/api-invoke.md).
