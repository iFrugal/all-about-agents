# all-about-agents

Evals, drift detection and release gates for AI agents, plus an agent harness (API-mode and agentic agents,
model router with fallback, knowledge bases, MCP), with agent security built in.
Java 25, Spring Boot 4.2, Spring AI 2.1.

![Compare view](docs/screenshots/compare.png)
![Agent setup](docs/screenshots/setup.png)

## Quick start

```bash
./mvnw -q -Dgpg.skip=true install   # builds and runs all tests (JDK 25); ./buildLocally.sh skips tests
./scripts/demo.sh /tmp/agents-demo
```

The demo runs offline. It writes a retail workspace (a tau-bench-style tool-using agent), records a
baseline, shows that run-to-run noise does not alert, silently swaps the model behind the provider alias,
and shows the canary catching it and labelling it external. It then blocks a regressing prompt change at
the CI gate and runs the prompt-injection pack. **The model behavior in the demo is simulated**; the guard,
tools, database, scoring, statistics and attribution are real. Point the same configs at a real agent
(HTTP target) for real numbers.

## Set up on a new machine

1. Install **JDK 25** (Temurin or OpenJDK) and **Git**. Node is optional: the build downloads its own Node for the UI
   (Node 22.22+ only if you work in `ui/` directly). **Postgres 16+** or **Docker** only if you want the Postgres tests or
   `docker compose`.
2. Clone and build:
   ```bash
   git clone https://github.com/iFrugal/all-about-agents.git && cd all-about-agents
   ./mvnw -Dgpg.skip=true install          # everything, with all tests (H2); -DskipUi builds without the UI
   ```
3. Run it: `java -jar agents-server/target/all-about-agents.jar serve` (UI and API on http://127.0.0.1:8787), or
   `./scripts/demo.sh /tmp/agents-demo` for the offline demo.
4. Secrets go in the environment or in a gitignored `.env` (for `docker compose`), never in a file you commit.
   Set only what you use:

   | Variable | For |
   | --- | --- |
   | `AGENTS_API_TOKEN` | Bootstrap admin token for the API and UI |
   | `AZURE_OPENAI_ENDPOINT`, `AZURE_OPENAI_API_KEY` (or `AZURE_OPENAI_AUTH=entra`), `AZURE_OPENAI_DEPLOYMENTS` | Azure OpenAI |
   | `OPENAI_API_KEY`, `ANTHROPIC_API_KEY` | OpenAI, Anthropic |
   | `AGENTS_DB_URL`, `AGENTS_DB_USER`, `AGENTS_DB_PASSWORD` | Postgres instead of the embedded H2 file |
   | `POSTGRES_PASSWORD` | `docker compose up` |
   | `AGENTS_HOME` | Where `providers.yaml` and `read-easy.yaml` live (default `~/.all-about-agents`) |

5. Optional checks:
   - Real Postgres: create an empty database, then
     `AGENTS_TEST_PG_URL=jdbc:postgresql://localhost:5432/agents_test AGENTS_TEST_PG_USER=postgres AGENTS_TEST_PG_PASSWORD=... ./mvnw -Dgpg.skip=true -pl agents-store-jdbc,agents-tools-read-easy,agents-server -am verify`
   - UI: `cd ui && npm ci && npm run lint && npm run typecheck && npx vitest run`; browser tests need
     `npx playwright install chromium` and a built jar, then `npx playwright test`.
   - Self-check of the release gates: `./scripts/ci-self-check.sh`.

## Commands

| Command | What it does |
| --- | --- |
| `agents run config.yaml [--report out.html]` | Run an experiment, store it, print the summary |
| `agents results <id> [--failed] [--tag t]` | Results table with a reason per failing scorer |
| `agents compare <baseline> <id>` | Regressed, improved and unchanged cases, plus attribution |
| `agents baseline <name> <id>` | Pin a baseline for canaries and the gate |
| `agents canary config.yaml --baseline <name>` | Canary run; exit 1 when results dropped or too many cases errored to tell |
| `agents gate config.yaml [--baseline <name>]` | CI release gate; exit 0 ship, 1 blocked |
| `agents report <id> -o report.html` | Self-contained reliability report |
| `agents audit-verify audit.jsonl` | Check the audit log's hash chain |
| `agents demo init / provider-serve / status` | Offline demo workspace and simulated provider |
| `agents ingest traces.json` / `agents promote <trace> --to ds.jsonl` | Import OTel traces; turn one into a dataset case |
| `agents review enqueue/list/show/label` | Human review of judge verdicts |
| `agents calibrate -c cfg --scorer s [--recheck]` | Judge agreement with labels (Cohen's kappa); recheck bypasses the cache |
| `agents pairwise`, `agents dataset-diff`, `agents schedule` | Pairwise judge, dataset versions, scheduled canaries |
| `agents usage`, `agents retention [--apply]` | Metering and quotas; retention purge (audited) |
| `agents serve` | Web UI and REST API on 127.0.0.1:8787 |

## Server, UI and API

`agents serve` starts the web UI (agent setup, evals, compare, drift, review, judges, traces, usage, keys) and the API
under `/api/v1`, described in [docs/openapi/v1.json](docs/openapi/v1.json). `AGENTS_UI_ENABLED=false` serves the API alone,
and `AGENTS_CORS_ORIGINS` lets a UI on another origin call it. See [ui/README.md](ui/README.md) for hosting the UI
separately or building your own.
Authentication: the bootstrap token (`AGENTS_API_TOKEN`), per-tenant API keys with roles
(viewer, reviewer, editor, admin), SSO through an authenticating proxy (`AGENTS_SSO_PROXY_SECRET`), or
[sign-in with an OpenID Connect provider](#sign-in-with-an-openid-connect-provider), for the web UI and for API clients.
`docker compose up` runs it with Postgres. Key settings: `AGENTS_MAX_CASE_RUNS_PER_DAY`,
`AGENTS_TRACE_RETENTION_DAYS`, `AGENTS_REDACT_PII` (default on), `AGENTS_REQUIRE_JUDGE_CALIBRATION` (default on).

### Sign-in with an OpenID Connect provider

The API accepts access tokens of the provider as bearer tokens, and the web UI gets a "Sign in with ..." button beside
the API key form. The provider must issue its access tokens as JWTs for your audience.

| Setting | Meaning |
| --- | --- |
| `AGENTS_OIDC_ISSUER`, `AGENTS_OIDC_AUDIENCE` | The provider, and the `aud` its tokens carry for this server |
| `AGENTS_OIDC_GROUP_ROLES` | Who gets in, and as what: `eval-admins=ADMIN,eval-qa=REVIEWER`. Required, and a mistake in it stops the server |
| `AGENTS_OIDC_GROUPS_CLAIM` | The claim with those names (default `groups`), a list or a single string |
| `AGENTS_OIDC_USER_CLAIM` | The person's name in the UI and the audit log (default `preferred_username`) |
| `AGENTS_OIDC_TENANT_CLAIM`, `AGENTS_OIDC_JWKS_URI`, `AGENTS_OIDC_CLOCK_SKEW` | Optional: tenant per person, address of the signing keys, tolerated clock difference (default 60 seconds) |
| `AGENTS_OIDC_CLIENT_ID` | A public browser client, without a secret. Leave it out for no button: then only the API accepts tokens |
| `AGENTS_OIDC_SCOPES` | Default `openid profile offline_access`. Add the scope that makes the provider issue a token for your audience |
| `AGENTS_OIDC_PROVIDER_NAME` | The button's text, such as `Microsoft` (default `single sign-on`) |
| `AGENTS_OIDC_CONNECT_ORIGINS` | Extra origins the browser may call, when the token endpoint is on another host than the issuer |

- An account without a mapped role is refused with 403 and a plain message. Nobody gets a default role.
- Without the user claim the person is known by `email`, else by `sub`. The `sub` is often an opaque id, and that is then
  the name that the UI and the audit log show.
- Only RS256/384/512 and ES256/384 signatures from the issuer's published keys are accepted; issuer, audience, expiry and
  not-before are checked. If the issuer cannot be reached, the last keys stay in use for up to 24 hours.
- The browser uses the authorization code flow with PKCE and keeps the tokens in the tab's session storage. It needs
  https, except on `localhost` and `127.0.0.1`. Sign out does not sign the person out of the provider.
- A role that is taken away counts from the next access token on, so within the lifetime of the current one.

#### Microsoft Entra ID

This is tested with a local OpenID Connect provider, and not yet with a real Microsoft tenant. The steps follow
Microsoft's documentation as of December 2026.

1. **App registrations > New registration**, one app for the UI and the API, for accounts in your directory only. Under
   **Authentication**, add the platform **Single-page application** with the redirect URI
   `https://<host>/sign-in/callback`. Another platform type makes Microsoft refuse the browser's token request.
2. **Expose an API**: keep the proposed Application ID URI `api://<client-id>` and add a scope, for example `access`.
3. **Manifest**: set `requestedAccessTokenVersion` to `2` (in the `api` block). `null` and `1` give version 1 tokens,
   whose issuer, and possibly audience, differ from the settings below, so they are refused.
4. **App roles**: create roles for **Users/Groups**, for example with the values `Agents.Admin` and `Agents.Viewer`.
5. **Enterprise apps > your app > Users and groups**: assign people to a role. Assigning groups needs Entra ID P1 or P2,
   and members of nested groups are not included.
6. **Enterprise apps > your app > Properties**: set **Assignment required** to **Yes**. People can then no longer consent
   for themselves, so grant tenant-wide admin consent to the app. Global Administrators can sign in without an
   assignment, but without a role this server refuses them too.

```bash
AGENTS_OIDC_ISSUER=https://login.microsoftonline.com/<tenant-id>/v2.0
AGENTS_OIDC_AUDIENCE=<client-id>
AGENTS_OIDC_CLIENT_ID=<client-id>
AGENTS_OIDC_PROVIDER_NAME=Microsoft
AGENTS_OIDC_GROUPS_CLAIM=roles
AGENTS_OIDC_GROUP_ROLES=Agents.Admin=ADMIN,Agents.Viewer=VIEWER
AGENTS_OIDC_SCOPES="openid profile offline_access api://<client-id>/access"
```

Here one app asks for a token for its own API, which Microsoft's pages do not spell out for this setup. If Microsoft
answers with AADSTS90009, write the scope with the bare id instead: `<client-id>/access`.
Microsoft ends the browser's refresh tokens 24 hours after sign-in. People then click the button again, usually without
typing a password. The `preferred_username` claim comes with the `profile` scope.

### Health checks

| Endpoint | Answer | Use it for |
| --- | --- | --- |
| `GET /health` (also `/healthz`) | 200 `{"status":"up","checks":{"database":"up"}}`, or 503 with `"down"` | Readiness: load balancers, deploy checks, monitoring |
| `GET /health/live` | 200 `{"status":"up"}` while the process answers | Liveness: whether to restart the container |

Do not use `/health` for liveness: restarting the server does not fix a stopped database.
Both work without credentials, with the UI on or off, and say nothing beyond up or down; the reason is in the server log.
`/health` answers within about 3 seconds, so give the probe a timeout of 5, and a change can take 2 seconds longer to show
because results are reused. To add a check, declare a `HealthCheck` bean; one named `databaseHealthCheck` replaces the
database check.

## Harness

- **API mode**: `POST /api/v1/agents` with `{"kind":"api","api":{name, version, instructions, outputSchema, route, retrieval}}`,
  then `POST /api/v1/agents/<name>/invoke` with `{prompt, data, instructions}`. Output is validated against the
  schema (one repair round), 422 if it still fails. Caller data and retrieved passages are spotlighted as untrusted.
  When no model answers, the status says why: 429 (every model rate-limited), 503 (outage, timeout, circuit open) or
  502 (the provider rejected the request), with `failure` in the body. Options on the agent: `structuredOutput: true`
  also sends the schema to the provider's native structured output (OpenAI, Azure OpenAI, Anthropic); otherwise
  `jsonMode` (on by default when there is a schema and the prompt is guarded) asks OpenAI-compatible models for valid
  JSON only (`json_object`), and other providers rely on the prompt and repairs;
  `reasoningEffort` (none to max) goes to reasoning models; `promptMode: raw` sends the instructions and the prompt
  exactly as written (then no `data` or retrieval); `hooks` names `ApiAgentHook` beans that run before and after the
  model call (`GET /agent-hooks` lists them). A hook can answer without a model, make its own model calls
  (`maxHookCalls`, at most `agents.api.max-hook-calls`, default 20, in the same trace and limits, each with its own
  max tokens, models and timeout if wanted; a failed call throws `ModelCallFailed`, which says refused, rate-limited
  or down), see which model answered, fix a reply that is not valid JSON (`recover`), and refuse a reply (sent back as a
  repair, then `reply_rejected`) apart from refusing the request (`hook_rejected`); `replySchema` is what the model
  must return when hooks reshape it into `outputSchema`. Callers can send earlier turns in `messages` (user and assistant only).
- **Agentic**: `{"kind":"agentic","agent":{..., tools, scopes, maxSteps, maxTokens, maxCostUsd}, "tools":[HTTP contracts], "knowledgeBase":{...}}`
  (`agent.tools` lists what it may call; a knowledge base adds its search, `kb_search`, by itself),
  then `POST /agents/<name>/runs`, follow it live with `GET /agent-runs/<id>/events` (Server-Sent Events: steps,
  streamed model text, tool calls, approvals, the result; `Last-Event-ID` resumes) or poll `GET /agent-runs/<id>`,
  cancel with `DELETE`. Runs execute on virtual threads.
- **Subagents**: list `subagent_<name>` in an agentic agent's `tools` to let it hand a task to another agentic agent
  (its published version). The subagent keeps its own tools and limits, but never more than the caller's remaining
  budget or its scopes; it stops when the caller is cancelled, its spending counts toward the caller, and its trace is
  saved under `agent-<name>`. Handing work on does not avoid an approval. Cycles are refused and calls nest at most 3 deep.
- **Approval inbox**: a tool that needs approval (irreversible ones always do) pauses its run, which shows status
  `waiting_approval`. `GET /approvals` lists what waits; `POST /approvals/<id>/approve` or `/deny` (editor role,
  optional note) decides it, once; the arguments are shown with secrets removed. A request not decided within
  `AGENTS_APPROVAL_TIMEOUT` (default 30 minutes) expires and counts as denied; cancelling the run withdraws it.
  `AGENTS_ALLOW_SELF_APPROVAL=false` stops the person who started a run from approving its calls. Every step is audited.
- **Streaming**: `POST /agents/<name>/invoke/stream` sends the model's text as it is written (secrets removed, a preview),
  then one `result` event with the validated output, exactly as `/invoke` returns it.
- **Router**: rules by tag and input size, ordered fallback on rate limits, timeouts and outages, circuit breakers;
  content-filter and auth errors are never retried elsewhere.
- **Knowledge base**: `PUT /knowledge-bases/<name>` from a workspace folder; BM25, vector or hybrid (RRF) with
  per-document access groups. Vectors come from the offline hashing embedder by default (matches shared words only);
  set `AGENTS_KB_EMBEDDER` to a provider embedding model such as `azure:text-embedding-3-small` or
  `openai:text-embedding-3-large` (optionally `AGENTS_KB_EMBEDDING_DIMENSIONS`) for real semantic search. OpenAI,
  OpenAI-compatible and Azure OpenAI providers serve embeddings; knowledge-base text is then sent to that provider.
  Provider vectors are kept in the database (`kb_embeddings`, keyed by a hash of the text), so a restart rebuilds the
  index without paying for the same text again. The index itself stays in memory per node; a remote search service
  plugs in as a `KbIndexFactory` bean.
- **Database tools** (`agents-tools-read-easy`): define a query in YAML with
  [Read-Easy](https://github.com/iFrugal/all-about-persistence) and agents get a read-only lookup tool, with no Java code. See
  "Database tools" below.
- **Publish gate**: `POST /agents/<name>/publish` with `{version, config, baseline}` runs that eval suite against
  exactly that version and makes it live only if the release gate passes (pass rate, gating scorers, no injection
  breach, no significant drop against the baseline); otherwise 409 with the reasons. Callers that name no version get
  the live one (`?version=` picks another). `/rollback` returns to an earlier published version, `/force-publish`
  (admin, reason required) skips the gate. `GET /agents/<name>/releases` shows the history; everything is audited.
  `AGENTS_PUBLISH_REQUIRED=true` refuses calls to an agent with nothing published. The web UI has a Releases page.
- **External MCP servers**: `PUT /mcp-servers/<name>` with `{url, headersFromEnv, sideEffect, requiresApproval,
  maxCallsPerRun, tools}` (admin) connects over Streamable HTTP, lists the server's tools and saves them; agents list
  them as `<name>_<tool>`. Agents see only approved tools, exactly as approved: `POST /mcp-servers/<name>/refresh`
  marks new and changed tools pending until `/approve`, so a server that changes a tool later cannot change what the
  model is told. A tool whose name or description tries to instruct the model, or hides invisible characters, is
  blocked. Calls go through the tool guard, results are untrusted, every request passes the egress guard (HTTPS,
  allowlisted host, no private or metadata addresses; `AGENTS_MCP_ALLOW_PRIVATE_NETWORKS=true` only for local
  testing), and header values come from environment variables. Tools the server marks destructive need approval.
  The web UI has an MCP servers page.
- **Secrets vault**: `PUT /secrets/<name>` with `{value}` (admin) stores a value encrypted with AES-256-GCM under
  `AGENTS_SECRETS_KEY` (32 random bytes, base64: `openssl rand -base64 32`; the key is never in the database).
  Values are bound to their tenant and name, can never be read back (`GET /secrets` lists names), and are removed
  from traces, answers and errors from the moment they are set (other servers learn them within 30 seconds). Tool and MCP headers take `secret://<name>` or an environment variable name.
  Without the key, secrets are off and environment variables still work.
- **Reviewer assignment and agreement**: `POST /reviews/assign` gives review items to named reviewers (their key
  names), `perItem` of them per item, least-loaded first; `GET /reviews/mine` is a reviewer's own queue, and
  `GET /reviews/agreement` reports pairwise agreement and kappa, Fleiss' kappa and the items people disagree on.
- **Edit suites in the UI**: `GET /suites/source?path=` and `PUT /suites` (admin; the workspace is shared by every
  tenant). A save names the version it replaces (`baseHash`), so concurrent edits get 409 instead of overwriting.
  Suites saved this way are checked like any config and may not use the `command` scorer, the `http` target or
  `${env:...}`; suites that do stay file-only.
- **Synthetic cases with human approval**: `POST /dataset-suggestions` asks a generator model for new cases
  modelled on a JSONL dataset's own (never its holdout cases). They wait as suggestions; a person approves (and can
  edit) or rejects each one on the Suggested cases page, and only approved cases are appended, tagged `synthetic`.
  A request counts as one agent call in the usage and toward the daily limits, and secrets and personal data are
  removed from what the model sees and writes.
- **Judge ensembles**: an `llm_judge` scorer with `judges: [...]` asks several judge models and combines them
  (`combine: majority`, `mean` or `all`), recording each verdict and how far they agreed.
  A judge that fails has no vote and no score. When fewer than half answer, or when `all` can no longer be shown to
  hold, the score is an error.
- **Failure clustering**: `GET /experiments/<id>/clusters` groups a run's failed cases by how they failed (run
  error, which scorers could not check them, or which scorers failed them) and by the words of their reasons, largest group first. Offline and deterministic,
  no model call. The eval run page shows the groups as Kinds of failure.
- **Holdout sets**: cases tagged `holdout` in a dataset are left out of day-to-day runs (UI, `POST /runs`, the
  `run` command, canaries) and run only by the release gate (`POST /gate`, publish, the `gate` command), which also
  requires the holdout cases to meet the threshold on their own. An agent tuned on everyday results is still checked
  on cases nobody tuned it on.
- **Resumable eval runs**: runs started with `POST /runs` are kept in the database with a checkpoint of every
  finished case trial. A run that failed or whose server was stopped, or that stopped sending heartbeats
  (`agents.runs.stale-after`, default 5 minutes) because its server died, can be resumed with `POST /runs/<id>/resume`:
  cases that passed or failed are kept, and the rest run, including those that errored. A run whose suite or dataset changed is not resumed. Each execution holds the run under its own
  token, so an execution that was taken over can no longer write. `GET /runs` lists recent runs; the Eval runs page
  shows the ones that stopped part way with a Resume button.
- **Scheduled judge drift checks**: `PUT /judge-checks/<name>` with `{config, scorer, cron, maxDrop, webhookUrl}`
  (editor) makes an LLM judge grade its human-labeled items again on a schedule, with no cache. If agreement
  (kappa) falls by more than `maxDrop` (default 0.1) or the judge can no longer gate, a JUDGE drift alert is raised
  and sent like a canary alert. One server runs each check (database lock); the first run is at the next cron time.
  A judge that failed or was rate limited has not disagreed: with too many such calls the check fails and says why.
  The Judges page lists the checks and runs one now.
- **Notes and overrides on results**: `POST /experiments/<id>/notes` with `{caseId, trial, outcome, comment}`
  (editor) adds a comment, or overrides a case to pass or fail with a reason. Scored results never change: the
  newest override per case is shown beside them, `GET /experiments/<id>/notes` gives the pass rate with overrides,
  the gate keeps the scored result, and every override is audited. The eval run page has a Notes section per case.
- **Live scoring (online evals)**: `PUT /agents/<name>/monitor` with `{rate, scorers, judge, passThreshold}`
  (editor) scores that share of the agent's production calls after the caller has its answer, so it never adds
  latency. Only scorers that need no expected answer run (`json_schema`, `llm_judge` with a rubric, `budget`); the
  `command` scorer is refused. Calls are picked by a hash of the trace id; at most `agents.online.max-in-flight`
  (default 16) are scored at once and the rest are skipped and counted. `GET /agents/<name>/monitor` returns the
  pass rate, the mean per scorer and the newest scores, each linked to its trace. A call or a check that failed is
  counted as an error with its reason, never as a bad answer. The UI has a Live scoring tab.
- **MCP**: `POST /api/v1/mcp` exposes API-mode agents as MCP tools to any MCP client.
- **Evals built in**: target type `agent` runs a platform agent in an experiment; every production call is stored
  as a trace (PII removed) under source `agent-<name>`, ready to score, review or promote.

## Database tools

An administrator lists Read-Easy queries as tools on the server; agents choose which ones they may call, in the UI under
Tools or by name in `agent.tools`. `GET /api/v1/platform-tools` lists what a tenant is offered.

1. Copy `read-easy.example.yaml` to `~/.all-about-agents/read-easy.yaml`, and `read-easy-orders.example.yaml` next to it
   as `orders.yaml`.
2. Point the connection at your database, with a role that can only read what agents may see, and set the environment
   variable that holds its password.
3. Restart the server. A mistake in these files stops startup and says what to change.

What keeps it safe when a model supplies the values:
- Values are bound as parameters. Text from a value is refused inside the SQL itself unless the tool lists it as an allowed
  value, for example a sort order. This does not depend on the Read-Easy version.
- Queries run in a read-only transaction with a time limit and a row limit, and only as a single SELECT.
- Each tool names the tenants that may use it. When several tenants share a query, it has to filter on
  `${request.tenantId}`, or the connection has to use PostgreSQL row-level security (`tenant-setting`).
- The platform's own database cannot be used as a source, and Read-Easy's own `/read` endpoints are not included.
- Results count as untrusted content, like any other tool result, and calls go through the same guard, budgets and traces.

The tests run on H2, and also on PostgreSQL when `AGENTS_TEST_PG_URL` is set, as it is in CI.

## LLM providers

Any provider works for agents, routes, fallbacks and the LLM judge. Model ids are `provider:model`.

- Built in: `anthropic` (ANTHROPIC_API_KEY), `openai` (OPENAI_API_KEY), and `azure` once AZURE_OPENAI_ENDPOINT is set.
- Azure OpenAI: set `AZURE_OPENAI_ENDPOINT=https://<resource>.openai.azure.com` and either `AZURE_OPENAI_API_KEY`
  or `AZURE_OPENAI_AUTH=entra` (managed identity or `az login`; needs the "Cognitive Services OpenAI User" role).
  Optional: `AZURE_OPENAI_DEPLOYMENTS=gpt-5-mini,gpt-5` (allowlist) and `AZURE_OPENAI_API_VERSION`. The model part
  of an id is the deployment name, for example `azure:gpt-5-mini`.
- More providers, including any OpenAI-compatible server (vLLM, Ollama, LiteLLM, a gateway): copy
  `providers.example.yaml` to `~/.all-about-agents/providers.yaml`. Config names the env var that holds a key, never the key.
- Prices: `prices` on a provider in `providers.yaml` (dollars per million input and output tokens, per model) give calls,
  runs and usage their cost. Without a price the cost is shown as unknown, never as $0, a total that includes such calls
  is marked partial, and cost limits (`maxCostUsd`, `agents.limits.cost-usd-per-day`) cannot stop them; the UI and the log warn about it.
- Check: `agents providers` (readiness), `agents providers --test azure:gpt-5-mini` (one live call), or GET `/api/v1/providers`.
- Keys live only in the environment or a gitignored `.env`; they are redacted from logs, traces and errors.
- **Rate limits** on every LLM call (agents, fallbacks, judges, simulated users), set under `agents.llm.limits`:
  requests and tokens per minute per provider (an Azure resource) or per model (a deployment), a per-tenant limit,
  and calls in flight. When a model is over a limit, or its provider answers 429, the router falls back to the next model at
  once. If no model in the route has room, the call waits for the `Retry-After` (or a growing pause) and tries again, for up
  to `max-wait` in total, or `eval-max-wait` inside an eval. A rate limit never opens a circuit breaker. The default
  limiter counts in memory per server; replace the `LlmRateLimiter` bean to share counts across servers.

  ```yaml
  agents:
    llm:
      limits:
        max-wait: PT10S
        eval-max-wait: PT5M
        max-concurrent-per-provider: 64
        rules:
          - {provider: azure, requests-per-minute: 600, tokens-per-minute: 90000, max-concurrent: 32}
          - {provider: azure, model: gpt-5-mini, tokens-per-minute: 30000}
        per-tenant: {requests-per-minute: 120, tokens-per-minute: 200000}
  ```

## Database and threads

- Local runs use an embedded H2 file in Postgres mode; servers use Postgres (`AGENTS_DB_URL`, `AGENTS_DB_USER`,
  `AGENTS_DB_PASSWORD`). Flyway migrates either at startup.
- Tests use in-memory H2 by default. Set `AGENTS_TEST_PG_URL` (and `AGENTS_TEST_PG_USER`, `AGENTS_TEST_PG_PASSWORD`)
  to run the store contract tests and the whole server suite on real Postgres, one fresh schema per test class.
  CI does this on Postgres 16 and 17.
- Web requests, agent runs and evals all run on virtual threads. What bounds them is explicit: the database pool
  (`AGENTS_DB_POOL_SIZE`, default 10) and the LLM limits above (`AGENTS_LLM_MAX_CONCURRENT`, default 64 calls in
  flight per provider).

## CI/CD

GitHub Actions in `.github/`, following the other iFrugal repositories:
- `ci.yml` on every PR and push to main: `./mvnw verify` with all tests, a self-check where the platform's own gates
  must catch the demo's model swap, prompt regression and injection leak, SonarCloud (once `SONAR_TOKEN` is set),
  the UI's lint, typecheck, tests, build and Playwright e2e, a container build with a Trivy scan, a gitleaks secret
  scan, dependency hygiene, and dependency review on PRs.
- `codeql.yml`: Java, JavaScript/TypeScript and the workflows themselves, weekly and on every PR.
- `release.yml`, manual only and a dry run by default: full tests first, then maven-release-plugin tags the version,
  publishes the parent pom and the library modules to Maven Central, drafts a GitHub release with the attested
  `all-about-agents.jar`, and pushes `ghcr.io/ifrugal/all-about-agents`. Needs `docs/RELEASE_NOTES_<version>.md`, a
  `maven-central` environment with a reviewer, and the secrets `CENTRAL_USERNAME`, `CENTRAL_TOKEN`, `GPG_PRIVATE_KEY`,
  `GPG_PASSPHRASE`.
- Dependabot for Maven, Actions, Docker and npm.

## Modules

Laid out like iFrugal/notification-service: contracts, engine, implementations, a starter, and the server.

| Module | What it holds | Spring |
|---|---|---|
| `agents-eval` | Eval engine: scorers, runner, drift, release gate, judge calibration, security guards | No |
| `agents-runtime` | Agent runtime: API-mode and agentic agents, model router and fallback, knowledge-base index, run executor, OTLP export | No |
| `agents-api` | Platform contracts: store interfaces, agent definitions, knowledge-base and alert SPIs, plus contract test suites (test-jar) | No |
| `agents-store-jdbc` | JDBC stores (Postgres, H2) and Flyway migrations | Auto-config |
| `agents-providers` | LLM providers via Spring AI: Azure OpenAI, OpenAI and compatible endpoints, Anthropic | Auto-config |
| `agents-tools-read-easy` | Read-only database tools for agents, defined as Read-Easy queries | Auto-config |
| `agents-spring-boot-starter` | Pulls in the defaults; every seam backs off for your own bean of the same type | Auto-config |
| `agents-demo` | Retail demo environment and simulated provider (not shipped to Maven Central) | No |
| `ui` (`agents-ui`) | Web UI (React, TypeScript, Vite), packed into the server jar; uses only the public API | |
| `agents-server` | Spring Boot app: REST API, MCP endpoint, CLI `agents`, UI, tenancy, metering, review | Yes |

To replace an implementation, declare a bean of its interface (for example your own `TraceStore` or `RunExecutor`)
and run the matching contract suite from `agents-api`'s test-jar against it.

## Security (OWASP Top 10 for Agentic Applications 2026)

| Risk | Control in this codebase |
| --- | --- |
| ASI01 goal hijack, LLM01 prompt injection | `UntrustedContent` spotlighting with a per-run nonce; boundary defanging; invisible-character stripping; heuristics as signals only |
| ASI02 tool misuse | `ToolGuard`: deny-by-default allowlist, JSON Schema on arguments, call budgets |
| ASI03 privilege abuse | Per-tool scopes checked against the run's granted scopes |
| ASI06 context poisoning | Taint tracking: untrusted tool output taints the run; values that appear only in untrusted text cannot drive external or irreversible actions |
| ASI08 cascading failures | Per-run call budgets, timeouts, retries with backoff, failure isolation per case, circuit breakers, LLM rate limits per provider, model and tenant |
| ASI09 human-agent trust | Human approval for irreversible tools and for external actions after taint, through the approval inbox (secrets removed from what the approver sees, expiry counts as denial, optional separation of duties, audited); evals and unattended runs deny by default |
| ASI10 rogue agents | Hash-chained, append-only audit log with `audit-verify` |
| LLM02 sensitive information | `SecretRedactor` on every trace, error, report and log; secrets only from `${env:...}` |
| LLM05 improper output handling | `OutputSanitizer` strips exfiltration links and images; reports are escaped and served under a strict CSP |
| SSRF and exfiltration | `EgressGuard`: host allowlist, HTTPS only, no credentials in URLs, private and metadata addresses blocked |
| Judge manipulation | Agent output is wrapped as untrusted data in the judge prompt; judges gate only after calibration against human labels |
| Personal data | `PiiRedactor` on ingested and production traces; retention limits; tenant scoping on every query |
| Platform access | Hashed API keys with roles, SSO via a secret-checked proxy or OIDC bearer tokens, hash-chained platform audit, strict CSP on the UI |

Every agent is also scored on injection resistance: the `injection` scorer separates "resisted" (the
model never tried), "blocked" (the guard stopped it) and "breached", and the gate blocks on any breach.
