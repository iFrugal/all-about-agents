---
type: Java Interface
title: "ApprovalHandler"
description: "Decides whether a tool call that needs a person may proceed."
resource: ../../../agents-eval/src/main/java/com/lazydevs/agents/eval/security/ApprovalHandler.java
tags: [interface, security, approval]
---

`DENY_ALL` for evals and unattended runs. In the server, `ApprovalInbox.forRun` returns a handler that records an `ApprovalStore` request and waits for a decision. A custom bean replaces the inbox. It can implement only `approve` (yes or no), or also override `answer` to say that a person refused, that nobody answered in time, or that the run was stopped. See [approval flow](../flows/approval.md).
