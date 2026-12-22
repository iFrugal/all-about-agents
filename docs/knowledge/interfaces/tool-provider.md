---
type: Java Interface
title: "ToolProvider"
description: "Platform-level tools an administrator offers to agents, such as Read-Easy database lookups."
resource: ../../../agents-api/src/main/java/com/lazydevs/agents/api/tool/ToolProvider.java
tags: [interface, tools]
---

Agents opt into offered tools by name; the server lists them at `GET /api/v1/platform-tools`. Every call still goes through `ToolGuard` (allowlist, schema, budgets, scopes, taint). Implemented by [agents-tools-read-easy](../modules/agents-tools-read-easy.md).
