# Interfaces
* [ModelClient](model-client.md) - One model behind a provider: complete a request, or stream it to a DeltaSink.
* [ModelRouter](model-router.md) - Chooses a model by tag and input size and falls back in order on rate limits, timeouts and outages.
* [LlmRateLimiter](llm-rate-limiter.md) - Requests and tokens per minute, and calls in flight, per provider, model and tenant, for every LLM call.
* [Store interfaces](stores.md) - Every persistent concern is a tenant-scoped store interface with a contract suite; JDBC is the default implementation.
* [Target](target.md) - What an experiment calls for each case: an HTTP agent, a platform agent, or a conversation.
* [Scorer](scorer.md) - Scores one case result; scorers are registered by type and configured in the experiment YAML.
* [JudgeGateway](judge-gateway.md) - Runs an LLM judge prompt; agent output is passed as untrusted data, and verdicts are cached.
* [ToolProvider](tool-provider.md) - Platform-level tools an administrator offers to agents, such as Read-Easy database lookups.
* [ApprovalHandler](approval-handler.md) - Decides whether a tool call that needs a person may proceed.
* [ApiAgentHook](api-agent-hook.md) - Server code that runs before and after an API-mode agent's model call, for agents that name it.
* [HealthCheck](health-check.md) - Something the server cannot work without, reported by `GET /health`; the database check is the default.
