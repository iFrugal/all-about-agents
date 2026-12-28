---
type: Flow
title: "Approval"
description: "A tool call that needs a person pauses its run until someone approves, denies, or it expires."
tags: [flow, security, approval]
---

1. `ToolGuard` requires approval for irreversible tools, and for external actions after the run is tainted.
2. `ApprovalInbox` stores a pending request (arguments with secrets removed) and sets the run to `waiting_approval`.
3. `POST /approvals/{id}/approve|deny` (editor role) decides it once; 409 if already decided; optional rule against self-approval.
4. The waiting run polls the store, so a decision on another server is seen. Expiry, cancellation and interrupts count as denial. Every step is audited.
5. The model is told what happened: a person refused the call and it must not try again, or nobody answered in time. Without a person to ask (evals, unattended runs) it is told that the tool needs approval.

Interfaces: [ApprovalHandler](../interfaces/approval-handler.md), `ApprovalStore` in [stores](../interfaces/stores.md).
