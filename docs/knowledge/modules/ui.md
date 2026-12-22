---
type: Maven Module
title: "ui (agents-ui)"
description: "Web UI in React, TypeScript and Vite, packed into the server jar; uses only the public API."
resource: ../../../ui/src
tags: [module, ui]
---

# Holds
Agent setup, runs (live view over SSE), approvals inbox, evals, compare, drift, review, judges, traces, usage and keys. Types come from `docs/openapi/v1.json` via `npm run api:types`; `npm run api:check` fails when they drift. Tests: Vitest unit tests and Playwright e2e against the real jar with a stub provider.

# Depends on
The REST API of [agents-server](agents-server.md) only.
