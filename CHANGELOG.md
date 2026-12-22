# Changelog

All notable changes are listed here. Each release also has notes in `docs/RELEASE_NOTES_<version>.md`,
which the release workflow requires before it will publish that version.

## [Unreleased]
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
