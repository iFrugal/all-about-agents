# Modules
* [agents-eval](agents-eval.md) - Eval engine without Spring: scorers, runner, drift, release gate, judge calibration and the security guards.
* [agents-runtime](agents-runtime.md) - Agent runtime without Spring: API-mode and agentic agents, model router, knowledge-base index, run executor, LLM rate limits.
* [agents-api](agents-api.md) - Platform contracts: store interfaces, agent definitions, tool and alert SPIs, and contract test suites in a test-jar.
* [agents-store-jdbc](agents-store-jdbc.md) - JDBC implementations of every store, Flyway migrations, and their auto-configuration.
* [agents-providers](agents-providers.md) - LLM providers through Spring AI: Azure OpenAI, OpenAI and compatible servers, Anthropic; judge gateway and rate limiter beans.
* [agents-tools-read-easy](agents-tools-read-easy.md) - Read-only database tools for agents, defined as Read-Easy queries in YAML.
* [agents-spring-boot-starter](agents-spring-boot-starter.md) - Starter that pulls in the default implementations; each backs off for a user bean of the same type.
* [agents-demo](agents-demo.md) - Offline retail demo environment and simulated provider; not published.
* [ui (agents-ui)](ui.md) - Web UI in React, TypeScript and Vite, packed into the server jar; uses only the public API.
* [agents-server](agents-server.md) - Spring Boot application: REST API, MCP endpoint, CLI, UI hosting, tenancy, metering, review, canaries.
