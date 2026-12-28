---
type: Decision
title: "Security model (OWASP Agentic Top 10)"
description: "Agent security is enforced in code: guarded tools, untrusted-content spotlighting, taint, approvals, egress control, redaction and audit."
tags: [decision, security]
---

| Risk | Control |
|---|---|
| Goal hijack, prompt injection | `UntrustedContent` spotlighting with a per-run nonce, boundary defanging, invisible-character stripping |
| Tool misuse, privilege abuse | `ToolGuard`: deny-by-default allowlist, JSON Schema on arguments, budgets, per-tool scopes |
| Context poisoning | Taint tracking: values seen only in untrusted text cannot drive external or irreversible actions |
| Human-agent trust | [Approval flow](../flows/approval.md); evals and unattended runs deny |
| Sensitive information | `SecretRedactor` on traces, errors, logs and streamed text; provider keys from the environment; tool and MCP credentials from the environment or the encrypted, write-only `SecretVault` |
| Supply chain (tools) | External MCP tools are offered only as approved; changed definitions wait for approval; poisoned descriptions are blocked |
| Output handling, SSRF | `OutputSanitizer`; `EgressGuard` (HTTPS, host allowlist, private addresses blocked) |
| Cascading failures | Budgets, timeouts, circuit breakers, [LLM rate limits](../interfaces/llm-rate-limiter.md) |
| Sign-in | [Sign-in flow](../flows/sign-in.md): PKCE without a client secret, tokens in the tab's session storage only, no default role, `connect-src` opened for the provider's origins and nothing else |
| Rogue agents, platform access | Hash-chained audit; hashed API keys with roles; tenant scoping on every query |
