# Flows
* [Sign-in](sign-in.md) - From the sign-in button to a role: the provider, the code exchange in the browser, and the token checks on the server.
* [Agentic run](agentic-run.md) - From POST /agents/{name}/runs to a finished run with a trace, live events and audit.
* [API-mode invoke](api-invoke.md) - One structured call: caller data in, schema-validated output out, optionally streamed.
* [Approval](approval.md) - A tool call that needs a person pauses its run until someone approves, denies, or it expires.
* [Eval experiment and release gate](eval-experiment.md) - Run a config against a target, score it, compare with a baseline, and gate a release.
* [Publish gate](publish-gate.md) - A version goes live only after its eval suite passes the release gate on that version.
* [External MCP servers](external-mcp.md) - Remote MCP servers become tool sources; only approved tool definitions reach the model.
* [Live scoring](online-evals.md) - A sample of each agent's production calls is scored in the background with its monitor's scorers.
* [Canary and drift attribution](canary-drift.md) - Scheduled canaries rerun a config against a pinned baseline and label any drift internal, judge or external.
* [Human review and judge calibration](review-calibration.md) - Judge verdicts are queued for people, and a judge may gate only after agreeing with their labels.
