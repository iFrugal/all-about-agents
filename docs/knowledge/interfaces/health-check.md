---
type: Java Interface
title: "HealthCheck"
description: "Something the server cannot work without, reported by GET /health; the database check is the default."
resource: ../../../agents-api/src/main/java/com/lazydevs/agents/api/health/HealthCheck.java
tags: [interface, operations, extension]
---

`name()` is what callers see; `check()` returns when healthy and throws when not. `HealthController` in [agents-server](../modules/agents-server.md) reports every bean by name, and the server is up only when all are.

- `GET /health` and `GET /healthz`: 200 or 503, for readiness. `GET /health/live`: always 200 and looks at nothing, for liveness, since a restart does not fix a stopped database. Other paths below them are 404, never the UI page.
- The endpoints need no credentials, so the body is only up or down. The reason goes through `SecretRedactor` to the log, one line when a check goes down and one when it is back.
- `HealthMonitor` keeps a flood of requests off the database pool: one run of a check at a time, its result reused for 2 seconds, and 503 after 3 seconds without an answer. A check that ends later than that still counts as down, and the next request starts a new one.
- A hung check is never interrupted, because an interrupt makes H2 close its database file. A check therefore bounds its own waiting; it is not started again until it returns.
- The default, `JdbcHealthCheck` in [agents-store-jdbc](../modules/agents-store-jdbc.md), reads the `agents` table without returning rows, so missing migrations and a wrong schema count as down. A bean named `databaseHealthCheck` replaces it; any other `HealthCheck` bean is added to it.
