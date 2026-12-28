# all-about-agents 1.0.0

The first release: an agent harness with evals built in.
You configure an agent, its tools and its knowledge, decide how it is scored, and find out when it gets worse, also when the change was the model provider's.

## Highlights

**Agents**
- API mode: one request in, one answer out that matches your JSON Schema. Native structured output, hooks before and after the model call, and clear failure statuses.
- Agentic mode: the agent plans and calls tools itself, within budgets for steps, tokens and cost. Subagents, live progress, cancellation, and runs that can be started again after their server stopped.
- Tools over HTTP, MCP servers and Read-Easy database queries, all behind one guard: deny by default, arguments checked, irreversible calls approved by a person.
- Model routing with fallback and rate limits, for Azure OpenAI, OpenAI, Anthropic and any OpenAI-compatible endpoint.
- Knowledge bases, and a vault for the credentials of tools and MCP servers.

**Evals**
- Scorers for exact and structured matches, trajectories, end state and LLM judges, including ensembles of judges, plus human review.
- Drift and regression detection that says whether the agent, the judge or the provider changed.
- A release gate: a version goes live only after its eval suite passes. Holdout cases are checked on their own.
- Live scoring of production calls, scheduled checks of agents and judges, and eval runs that resume where they stopped.

**Operation**
- Web UI and REST API, described in `docs/openapi/v1.json`.
- Sign-in with API keys or any OpenID Connect provider, roles, tenants, and a hash-chained audit log.
- `GET /health` for readiness and `GET /health/live` for liveness.
- H2 to try it, PostgreSQL 16 or 17 to run it.

`CHANGELOG.md` has the details.

## Requirements

Java 25. The Spring modules are built with Spring Boot 4.2.

## Published artifacts

- Maven Central, group `com.github.ifrugal`: `all-about-agents` (parent), `agents-eval`, `agents-runtime`, `agents-api`,
  `agents-store-jdbc`, `agents-providers`, `agents-tools-read-easy`, `agents-spring-boot-starter`,
  `agents-server` (the server as a library), `agents-ui` and `agents-demo`.
- GitHub release: `all-about-agents-1.0.0.jar` (the server and CLI).
- Container image: `ghcr.io/ifrugal/all-about-agents:1.0.0`.

## Known limits

- Sign-in was tested with a local OpenID Connect provider, not yet with a live Microsoft Entra tenant.
