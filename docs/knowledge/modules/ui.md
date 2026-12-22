---
type: Maven Module
title: "ui (agents-ui)"
description: "Web UI in React, TypeScript and Vite, packed into the server jar; uses only the public API."
resource: ../../../ui/src
tags: [module, ui]
---

# Holds
Agent setup, runs (live view over SSE), approvals inbox, evals, compare, drift, review, judges, traces, usage and keys. The Traces page shows real use unless its filter asks for the calls that evals make.
When a knowledge base left passages out for lack of an access group, the trace, "Try it" and the search form say so.
Security events of an eval run are shown on the case they happened in.
Types come from `docs/openapi/v1.json` via `npm run api:types`; `npm run api:check` fails when they drift. Tests: Vitest unit tests and Playwright e2e against the real jar with a stub provider.

# Depends on
The REST API of [agents-server](agents-server.md) only.
