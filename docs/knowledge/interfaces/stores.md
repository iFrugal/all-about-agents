---
type: Java Interface
title: "Store interfaces"
description: "Every persistent concern is a tenant-scoped store interface with a contract suite; JDBC is the default implementation."
resource: ../../../agents-api/src/main/java/com/lazydevs/agents/api/store
tags: [interface, persistence]
---

# Stores
| Store | Holds |
|---|---|
| `ResultStore` | Experiments, case results, baselines |
| `TraceStore` | Ingested and production traces (redacted); a call made by an eval run is marked `inEval`, and traces stored before migration `V23` count as real use |
| `AgentStore`, `AgentRunStore` | Agent definitions; agentic runs and their `RunStatus`, with owner heartbeats, `interruptStale` and `restart` for durable runs |
| `ApprovalStore` | Approval requests: pending, approved, denied, expired, cancelled |
| `KnowledgeBaseStore` | Knowledge base definitions |
| `UsageStore` | Daily usage per tenant (eval runs, case runs, agent calls outside evals, tokens, cost) |
| `AuditStore` | Hash-chained platform audit, one chain per tenant |
| `ApiKeyStore` | Hashed API keys with roles |
| `ReviewStore` | Review items, labels, judge calibrations |
| `ScheduleStore` | Canary schedules with how their last check ended, and drift alerts with their delivery; `claim` gives each due time to one server |
| `ReleaseStore` | Agent release history; the newest entry is the live version |
| `McpServerStore` | Remote MCP servers and their approved tool lists |
| `JobLockStore` | Named locks shared by all servers, so a scheduled job runs on one server at a time |
| `EvalRunStore` | API eval runs, their per-case checkpoints and the owner token that fences old executions |
| `JudgeCheckStore` | Scheduled judge drift checks and their last result |
| `ResultNoteStore` | People's comments and outcome overrides on eval results (results stay unchanged) |
| `CaseProposalStore` | Suggested dataset cases waiting for a person; a pending one is decided once (approve or reject) |
| `ReviewAssignmentStore` | Which reviewers are asked to label which review items (several per item to measure agreement) |
| `EmbeddingCacheStore` | Provider embedding vectors keyed by embedder and text hash (text not stored), so re-indexing does not pay twice |
| `MonitorStore` | Live-scoring monitors per agent and the scores of sampled production calls |
| `SecretStore` | Encrypted secrets (ciphertext only; the key stays in the server) |
| `RetentionStore` | Counting and purging old traces and experiments |

Contracts live in [agents-api](../modules/agents-api.md)'s test-jar; implementations in [agents-store-jdbc](../modules/agents-store-jdbc.md). See [stores behind interfaces](../decisions/stores-behind-interfaces.md).
