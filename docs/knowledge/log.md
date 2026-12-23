# Log

* 2026-12-23 - Durable agentic runs (DurableRuns, V31 owner/heartbeat/task columns, RunStatus.INTERRUPTED, POST /agent-runs/{id}/restart).
* 2026-12-23 - Embedding cache (EmbeddingCacheStore, V30 kb_embeddings, api.kb.CachingEmbedder). First migration after the V20-V29 range kept for other branches.
* 2026-12-23 - Provider embeddings (providers.SpringAiEmbedder, agents.kb.embedder in HarnessDefaults).
* 2026-12-23 - OIDC bearer sign-in (tenancy.OidcJwtIdentity behind BearerIdentity; JDK signature checks, no new dependency).
* 2026-12-23 - Reviewer assignment and agreement (ReviewAssignmentStore, V19 review_assignments, ReviewAssignments, ReviewerController).
* 2026-12-23 - Suite editing (SuiteFiles, /suites; admin only; command scorer, http target and env refs stay file-only).
* 2026-12-23 - Subagents (runtime agentic.Subagent, AgenticAgent.CALLER, cycle and depth checks in AgentRuntime).
* 2026-12-23 - Synthetic cases with human approval (CaseProposalStore, V18 case_proposals, CaseSuggestions, /dataset-suggestions).
* 2026-12-23 - Judge ensembles (llm_judge judges + combine; calibration key covers every judge).
* 2026-12-23 - Failure clustering (agents-eval analysis.FailureClusters, GET /experiments/{id}/clusters).
* 2026-12-23 - Holdout sets: left out of day-to-day runs, checked on their own by the gate.
* 2026-12-23 - Resumable eval runs (EvalRunStore, V17, owner-token fencing).
* 2026-12-23 - Scheduled judge drift checks (JudgeCheckStore, V16, JUDGE alerts).
* 2026-12-23 - Result notes and outcome overrides (ResultNoteStore, V15).
* 2026-12-23 - JSON mode for API agents; hook ModelCallFailed, CallOptions, recover, configurable hook call ceiling.
* 2026-12-23 - Live scoring of production calls (MonitorStore, V14, OnlineEvals).
* 2026-12-23 - Secrets vault (SecretStore, V13) and secret:// references for tool and MCP headers.
* 2026-12-23 - ApiAgentHook: reply schema, hook model calls, answers without a model, reply_rejected.
* 2026-12-23 - Canary runs take a JobLockStore lock (V12), so several servers run a due check once.
* 2026-12-23 - External MCP servers flow and McpServerStore (V11).
* 2026-12-23 - API mode: failure statuses, native structured output, raw prompts, turns, ApiAgentHook.
* 2026-12-23 - Publish gate flow and ReleaseStore (V10).
* 2026-12-23 - agents-providers: OpenAI and Azure models that reject `max_tokens` or `temperature` are adapted to and remembered.
* 2026-12-22 - First bundle: modules, interfaces, flows and decisions, written from the code at the store-interfaces commit.
