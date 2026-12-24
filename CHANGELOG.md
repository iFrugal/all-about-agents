# Changelog

All notable changes are listed here. Each release also has notes in `docs/RELEASE_NOTES_<version>.md`,
which the release workflow requires before it will publish that version.

## [Unreleased]
- Durable agentic runs: runs left by a stopped server are marked `interrupted` (owner heartbeats, V31) and can be started again from their task (`POST /agent-runs/{id}/restart`, Start it again in the UI).
- Persistent embedding cache for knowledge bases (`EmbeddingCacheStore`, V30, `CachingEmbedder`).
- Provider embeddings for knowledge bases (`agents.kb.embedder`, `SpringAiEmbedder`): OpenAI, compatible servers and Azure OpenAI.
- OIDC sign-in from standard settings (issuer, audience, discovery or JWKS URI), tested against a local issuer.
- Reviewer assignment and agreement between reviewers (`ReviewAssignmentStore`, V19, `/reviews/assign`, `/reviews/mine`, `/reviews/agreement`).
- Edit eval suites in the UI (`SuiteFiles`, `/suites`), with version checks and no shell, HTTP-target or env access.
- Subagents: an agentic agent can call another as `subagent_<name>`, inside its caller's budget, scopes and cancellation.
- Synthetic dataset cases with human approval (`CaseProposalStore`, V18, `/dataset-suggestions`, Suggested cases page).
- Judge ensembles: `llm_judge` with `judges` and `combine` (majority, mean, all).
- Failure clustering on a run (`FailureClusters`, offline), shown as Kinds of failure on the run page.
- Holdout sets: cases tagged `holdout` run only in the release gate, which checks them on their own.
- Resumable eval runs: API runs are stored with a checkpoint per case trial (`EvalRunStore`, migration V17), survive
  a restart, and resume from the last finished case, with fencing against the execution they replaced.
- Scheduled judge drift checks: a judge re-grades its labeled items on a cron schedule, and a fall in agreement
  raises a JUDGE alert. New `JudgeCheckStore` (migration V16), Scheduled checks on the Judges page.
- Comments and outcome overrides on eval results, attributed and audited, beside the unchanged scored results, with
  a pass rate with overrides. New `ResultNoteStore` (migration V15).
- API mode: `jsonMode` asks OpenAI-compatible models for valid JSON only (`json_object`); on by default for guarded
  agents with a schema that do not use `structuredOutput`. Hooks: `ModelCallFailed` tells a refused call (content
  filter, bad request) from a rate limit or outage; `CallOptions` give one hook call its own max tokens,
  temperature, effort, models and timeout; `recover` can fix a reply that failed the reply schema or was not JSON;
  the `maxHookCalls` ceiling is set by `agents.api.max-hook-calls` (default 20, was a fixed 10).
- Live scoring (online evals): a per-agent monitor scores a sample of production calls in the background with
  scorers that need no expected answer, never the command scorer; summary and recent scores per agent, and a
  Live scoring tab. New `MonitorStore` (migration V14).
- Secrets vault: write-only secrets encrypted with AES-256-GCM (`AGENTS_SECRETS_KEY`), bound to tenant and name,
  referenced as `secret://name` in HTTP tool and MCP server headers, redacted once used, and a Secrets page.
  New `SecretStore` (migration V13).
- API-mode hooks: a separate reply schema for agents whose hooks reshape the output, model calls from a hook
  (capped by `maxHookCalls`, traced and rate-limited), answers without a model call, the answering model and usage in
  the hook context, and `ReplyRejected` (a repair, then `reply_rejected`) apart from `hook_rejected`.
- Fixed: with several servers on one database, every server ran the same due drift check. Each due check now
  takes a database lock (`JobLockStore`, migration V12) and runs on one server; `agents.canary.lock-at-most`
  (default 2 hours) frees the lock of a server that died mid-run.
- Fixed: an MCP tools/call that failed because no model answered (for example a 429) said "Output failed
  validation"; it now names the provider failure.
- External MCP servers as tool sources (Streamable HTTP): saved tool lists, approval of new and changed tools,
  blocking of poisoned descriptions, egress checks, and an MCP servers page. New `McpServerStore` (migration V11).
- Tests on Postgres release idle connections, so the whole server suite fits under the default connection limit.
- API mode: provider failures return 429, 503 or 502 with a `failure` field instead of 422; native structured
  output and reasoning effort reach OpenAI, Azure OpenAI and Anthropic; a raw prompt mode sends prompts exactly as
  written; callers can send earlier turns; `ApiAgentHook` beans run before and after the model call.
- Publish gate: a version goes live only after its eval suite passes the release gate on that exact version
  (`/agents/{name}/publish`); rollback, admin force-publish with a reason, release history, audit, and a Releases page
  in the web UI. Unpinned calls and MCP get the live version. New `ReleaseStore` (migration V10).
- Approval inbox: tool calls that need approval pause their run until a person approves or denies them (API and web
  UI), expire to a denial, are withdrawn when the run is cancelled, and are audited. Optional separation of duties.
- Streaming: providers stream tokens; agentic runs publish live events (`/agent-runs/{id}/events`, SSE) and API-mode
  calls can stream (`/agents/{name}/invoke/stream`). Secrets are removed from streamed text. The web UI shows runs
  live and streams answers.
- LLM rate limits from configuration: requests and tokens per minute per provider, model and tenant, calls in flight,
  and the provider's 429 Retry-After, for every model call including judges and simulated users.
- Web requests run on virtual threads, with an explicit database pool size.
- All SQL is behind store interfaces with contract tests (usage, audit, API keys, review, schedules and alerts,
  retention); the server no longer touches JDBC, and an architecture test enforces it. The audit chain is now
  protected against forks by a unique index, so concurrent writers on several servers keep one chain per tenant.
- Canary schedules run for every tenant, not only the default one.
- Run statuses are typed (`RunStatus`); the API still sends the same lower-case values.
- Tests run on real Postgres when `AGENTS_TEST_PG_URL` is set, and CI runs them on Postgres 16 and 17.
- Fixed: two queries failed on Postgres (untyped null parameters) while passing on H2: listing traces by source and
  listing review items by status.
- Database tools for agents (`agents-tools-read-easy`): Read-Easy queries in YAML become read-only lookup tools. New
  `ToolProvider` interface for tools the platform offers, `GET /api/v1/platform-tools`, and a picker on the Tools page.
- Web UI rewritten in React and TypeScript as the `ui` module: agent setup, evals, drift, review and administration.
  Packed into the server by default, can be turned off (`AGENTS_UI_ENABLED`) or hosted elsewhere (`AGENTS_CORS_ORIGINS`).
- OpenAPI description of the REST API in `docs/openapi/v1.json`, checked against the running server.
- API: `/agents`, `/alerts`, `/keys` and audit entries use camelCase names like every other response. New read endpoints
  for knowledge bases, agent runs, traces, eval configs and baselines.
- Fixed: `agents serve` did not start without an OpenAI key.

## [1.0.0] - not yet released
- First release: eval engine (static, LLM-judge, trajectory and end-state scorers), drift and regression detection
  with attribution, CI release gate, judge calibration, human review, the agent harness (API-mode and agentic agents,
  model router with fallback, knowledge base, MCP endpoint), pluggable LLM providers (Azure OpenAI, OpenAI, Anthropic,
  any OpenAI-compatible endpoint) and prompt-injection defenses mapped to the OWASP Top 10 for Agentic Applications.
