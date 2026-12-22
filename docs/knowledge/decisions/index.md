# Decisions
* [Java 25, Spring Boot 4.2, Spring AI 2.1](stack.md) - The platform is a Java 25 Maven multi-module build on Spring Boot 4.2 and Spring AI 2.1, laid out like other iFrugal projects.
* [Stores behind interfaces with contract tests](stores-behind-interfaces.md) - All persistence goes through store interfaces in agents-api; SQL exists only in agents-store-jdbc.
* [Security model (OWASP Agentic Top 10)](security-model.md) - Agent security is enforced in code: guarded tools, untrusted-content spotlighting, taint, approvals, egress control, redaction and audit.
* [Any LLM provider, Azure OpenAI first](any-llm-provider.md) - Models are addressed as provider:model; Azure OpenAI, OpenAI-compatible servers and Anthropic work through Spring AI.
* [Virtual threads with explicit limits](virtual-threads-and-limits.md) - Web requests, agent runs and evals run on virtual threads; the database pool and LLM limits are the explicit bounds.
* [Streaming with redaction](streaming-redaction.md) - Streamed text is redacted before it leaves the server, holding back a few words so a secret split across chunks never leaks.
* [Tests on H2 and real Postgres](h2-and-postgres-tests.md) - Tests use in-memory H2 in Postgres mode by default and real Postgres when AGENTS_TEST_PG_URL is set; CI runs both.
