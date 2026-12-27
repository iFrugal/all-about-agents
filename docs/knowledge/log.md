# Log

* 2026-12-27 - A server that stops ends its eval runs before it cuts off their waiting calls, so a run is never finished with the calls that the stop cut off.
* 2026-12-27 - Job locks keep their end time in microseconds, so a check on Linux with H2 gives its lock back; the first canary and judge-check tick waits one full tick.
* 2026-12-24 - Sign-in with an OpenID Connect provider in the web UI (BrowserSignIn, UiConfigController, ui lib/signin.ts), and OIDC accounts without a mapped role are refused with 403 instead of being viewers.
* 2026-12-24 - Health endpoints (`/health`, `/healthz`, `/health/live`; `HealthCheck` in agents-api, `JdbcHealthCheck`, `HealthMonitor`); mistyped probe paths are 404 instead of the UI page.
* 2026-12-23 - Durable agentic runs (DurableRuns, V31 owner/heartbeat/task columns, RunStatus.INTERRUPTED, POST /agent-runs/{id}/restart).
* 2026-12-23 - Embedding cache (EmbeddingCacheStore, V30 kb_embeddings, api.kb.CachingEmbedder). First migration after the V20-V29 range kept for other branches.
* 2026-12-23 - Provider embeddings (providers.SpringAiEmbedder, agents.kb.embedder in HarnessDefaults).
* 2026-12-23 - OIDC bearer sign-in (tenancy.OidcJwtIdentity behind BearerIdentity; JDK signature checks, no new dependency).
* 2026-12-23 - Case suggestions are metered (`JudgeResponse.usage`), limited, and free of secrets and personal data.
* 2026-12-23 - A run without its holdout cases and a gate run count as the same dataset in drift attribution, and scorer deltas cover shared cases only.
* 2026-12-23 - Subagents: traces made in evals are marked, untrusted content stays untrusted below the caller, and side effects count through every level.
* 2026-12-23 - Failure clusters keep cases that a scorer could not check apart from wrong answers, and leave advisory scorers out.
* 2026-12-23 - A judge of an ensemble that failed is never a vote or a score of 0, and `all` with a missing judge is an error unless another one failed the output.
* 2026-12-23 - Reviewer assignment and agreement (ReviewAssignmentStore, V19 review_assignments, ReviewAssignments, ReviewerController).
* 2026-12-23 - Suite editing (SuiteFiles, /suites; admin only; command scorer, http target and env refs stay file-only).
* 2026-12-23 - Subagents (runtime agentic.Subagent, AgenticAgent.CALLER, cycle and depth checks in AgentRuntime).
* 2026-12-23 - Synthetic cases with human approval (CaseProposalStore, V18 case_proposals, CaseSuggestions, /dataset-suggestions).
* 2026-12-23 - Judge ensembles (llm_judge judges + combine; calibration key covers every judge).
* 2026-12-23 - Failure clustering (agents-eval analysis.FailureClusters, GET /experiments/{id}/clusters).
* 2026-12-23 - Holdout sets: left out of day-to-day runs, checked on their own by the gate.
* 2026-12-23 - A resumed run repeats the cases that errored and keeps the rest; its usage and summary count both parts once (`EvalRunStore.replaceCase`, V27).
* 2026-12-23 - A stop of the server ends its eval runs as resumable and its scheduled checks as `FAILED`, without an alert; a publish audits its start.
* 2026-12-23 - Resumable eval runs (EvalRunStore, V17, owner-token fencing).
* 2026-12-23 - An agentic agent with a knowledge base is always offered `kb_search`, whether or not `agent.tools` lists it.
* 2026-12-23 - Scheduled judge checks follow the rules of the scheduled canaries (`CheckRunner`, V26), and a failed judge call is an error, not a disagreement.
* 2026-12-23 - Overrides also work on errored cases; the summary, the gate and every drift comparison keep using the scored results.
* 2026-12-23 - `json_schema` checks a plain-text reply as text when the schema asks for a string.
* 2026-12-23 - Scripted conversation turns may be plain strings, and one that says nothing is an error.
* 2026-12-23 - The latency of a case leaves out the time it waited for rate limits; the trace has it as `waitedMs`.
* 2026-12-23 - `timeoutSeconds` also applies to Anthropic models, and a timeout inside an SDK error is reported as one.
* 2026-12-23 - `GET /schedules` masks webhook addresses; a save keeps the stored one unless it sends a new one or an empty one.
* 2026-12-23 - A scorer that failed is left out of the case score instead of counting as 0.
* 2026-12-23 - An API-mode call that breaks after a paid model call, for example in a hook, keeps its trace and counts its tokens.
* 2026-12-23 - Live scoring: calls and checks that failed are counted as errors with their reason (V25), apart from bad answers, and calls made by evals are not sampled.
* 2026-12-23 - Every secret in the vault is redacted from the moment it is set, on every server, whether or not a tool has used it.
* 2026-12-23 - ui: Traces shows real use by default, Drift shows how checks and alert deliveries ended, and "Try it" takes access groups.
* 2026-12-23 - agents-server: a schedule first runs at its next cron time, an attempt uses up its time and stores its outcome, and alerts show whether they were delivered.
* 2026-12-23 - agents-store-jdbc: traces of calls made by evals are marked (`in_eval`), and `GET /traces?inEval=false` leaves them out.
* 2026-12-23 - agents-eval: a config or dataset that cannot be parsed is refused with its file name and line, as 400 over HTTP.
* 2026-12-23 - agents-eval: the tokens of failed and repeated agent calls count in the run's own totals (`TargetFailure`).
* 2026-12-23 - agents-server: a conversation with an API-mode agent sends the newest message as the prompt and the earlier ones as `data.conversation`.
* 2026-12-23 - agents-runtime: API-mode retrieval searches with the prompt and the caller's data, not the prompt alone.
* 2026-12-23 - agents-server: an agent target takes `options.groups`; the trace, `notices` of an invoke and `_meta` of an MCP call say when passages were left out for lack of an access group.
* 2026-12-23 - agents-eval: `ApprovalHandler.answer` says why a call was denied, so the model is told that a person refused it or that nobody answered.
* 2026-12-23 - agents-runtime: an agent or tool saved with a JSON null for its schema has no schema, so an API-mode agent without one accepts plain text.
* 2026-12-23 - agents-runtime: a rate-limited model is waited for and asked again within a bound, longer in evals, and never opens its circuit breaker.
* 2026-12-23 - agents-providers: prices per model are configurable; without one the cost of a call is unknown instead of 0.
* 2026-12-23 - agents-server: usage counts each case run, agent call and token once; agent calls outside evals have their own count.
* 2026-12-23 - agents-runtime: traces record the redacted input of the agent; promoting a trace without one is refused.
* 2026-12-23 - agents-eval: errored case runs are left out of drift detection and counted; too many of them make the check inconclusive.
* 2026-12-23 - agents-eval: a drift report has a verdict; only a significant drop is an alert, and a significant rise is an improvement.
* 2026-12-23 - agents-eval: scorer failures are counted per scorer in the run summary, and a scorer that counts makes the case an ERROR.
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
