---
type: Maven Module
title: "agents-tools-read-easy"
description: "Read-only database tools for agents, defined as Read-Easy queries in YAML."
resource: ../../../agents-tools-read-easy/src/main
tags: [module, tools]
---

# Holds
A [ToolProvider](../interfaces/tool-provider.md) that turns configured Read-Easy queries into agent tools. Values are bound as parameters, queries run as a single SELECT in a read-only transaction with time and row limits, each tool names the tenants that may use it, and results are untrusted content.

# Depends on
[agents-api](agents-api.md), Read-Easy from iFrugal/all-about-persistence.
