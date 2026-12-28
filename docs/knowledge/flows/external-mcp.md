---
type: Flow
title: "External MCP servers"
description: "Remote MCP servers become tool sources; only approved tool definitions reach the model."
tags: [flow, security, tools, mcp]
---

1. An admin calls `PUT /mcp-servers/{name}`. `McpServers` checks the URL with `EgressGuard`, connects with `McpHttpClient` (Streamable HTTP: initialize, tools/list), and reviews each tool: local name `<server>_<tool>`, a hash of its definition, and a block if the name or description carries injection signals or invisible characters.
2. The tool list is saved in `McpServerStore` with a status per tool: offered, pending or blocked.
3. `McpServers` is a `ToolProvider`, so agents list offered tools like any platform tool. The model sees the saved description and schema, not the live ones.
4. A call runs through `GuardedToolbox` (budgets, approval for destructive tools, untrusted results) and then tools/call on the server.
5. `POST /mcp-servers/{name}/refresh` compares hashes: new and changed tools become pending, removed ones go. `/approve` offers them again. Blocked tools cannot be approved. Every change is audited.

Interfaces: [ToolProvider](../interfaces/tool-provider.md), `McpServerStore` in [stores](../interfaces/stores.md).
