---
type: Maven Module
title: "agents-server"
description: "Spring Boot application: REST API, MCP endpoint, CLI, UI hosting, tenancy, metering, review, canaries."
resource: ../../../agents-server/src/main/java/com/lazydevs/agents/server
tags: [module, server]
---

# Holds
- REST under `/api/v1` (`docs/openapi/v1.json`), MCP at `/api/v1/mcp`, the `agents` CLI, and `all-about-agents.jar`.
- `HealthController`: `/health`, `/healthz` and `/health/live`, outside `/api/v1` and without authentication. `HealthMonitor` runs the checks; see [HealthCheck](../interfaces/health-check.md).
- Harness services: `AgentRuntime`, `ApprovalInbox`, `RunEvents` (SSE). See [agentic run](../flows/agentic-run.md) and [approval](../flows/approval.md).
- Platform services: `EvalService`, `Metering`, `Retention`, `ReviewService`, `CanaryService`, `AlertSink`, `ApiKeyService`, `PlatformAudit`. All reach the database through [stores](../interfaces/stores.md).
- `ArchitectureTest` (ArchUnit) enforcing the layering.

# Depends on
Every library module through interfaces; implementations come from the [starter](agents-spring-boot-starter.md).
