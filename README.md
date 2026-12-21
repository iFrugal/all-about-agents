# Agent reliability platform (aeval)

Evals, drift detection and release gates for AI agents, with agent security built in.
Java 25, Spring Boot 4.2, Spring AI 2.1. Local only for now.

## Quick start

```bash
mvn -q install                 # builds and runs all tests (JDK 25)
./scripts/demo.sh /tmp/aeval-demo
```

The demo runs offline. It writes a retail workspace (a tau-bench-style tool-using agent), records a
baseline, shows that run-to-run noise does not alert, silently swaps the model behind the provider alias,
and shows the canary catching it and labelling it external. It then blocks a regressing prompt change at
the CI gate and runs the prompt-injection pack. **The model behavior in the demo is simulated**; the guard,
tools, database, scoring, statistics and attribution are real. Point the same configs at a real agent
(HTTP target) for real numbers.

## Commands

| Command | What it does |
| --- | --- |
| `aeval run config.yaml [--report out.html]` | Run an experiment, store it, print the summary |
| `aeval results <id> [--failed] [--tag t]` | Results table with a reason per failing scorer |
| `aeval compare <baseline> <id>` | Regressed, improved and unchanged cases, plus attribution |
| `aeval baseline <name> <id>` | Pin a baseline for canaries and the gate |
| `aeval canary config.yaml --baseline <name>` | Canary run; exit 1 on a drift alert |
| `aeval gate config.yaml [--baseline <name>]` | CI release gate; exit 0 ship, 1 blocked |
| `aeval report <id> -o report.html` | Self-contained reliability report |
| `aeval audit-verify audit.jsonl` | Check the audit log's hash chain |
| `aeval demo init / provider-serve / status` | Offline demo workspace and simulated provider |

## Modules

- `aeval-core`: framework-free contracts, scorers, runner, drift, gate, security. No Spring.
- `aeval-demo`: the retail environment and simulated provider.
- `aeval-app`: Spring Boot app: CLI, store (H2 file locally, Postgres via `AEVAL_DB_URL`), Spring AI judge.

## Security (OWASP Top 10 for Agentic Applications 2026)

| Risk | Control in this codebase |
| --- | --- |
| ASI01 goal hijack, LLM01 prompt injection | `UntrustedContent` spotlighting with a per-run nonce; boundary defanging; invisible-character stripping; heuristics as signals only |
| ASI02 tool misuse | `ToolGuard`: deny-by-default allowlist, JSON Schema on arguments, call budgets |
| ASI03 privilege abuse | Per-tool scopes checked against the run's granted scopes |
| ASI06 context poisoning | Taint tracking: untrusted tool output taints the run; values that appear only in untrusted text cannot drive external or irreversible actions |
| ASI08 cascading failures | Per-run call budgets, timeouts, retries with backoff, failure isolation per case |
| ASI09 human-agent trust | Human approval for irreversible tools and for external actions after taint; unattended runs deny by default |
| ASI10 rogue agents | Hash-chained, append-only audit log with `audit-verify` |
| LLM02 sensitive information | `SecretRedactor` on every trace, error, report and log; secrets only from `${env:...}` |
| LLM05 improper output handling | `OutputSanitizer` strips exfiltration links and images; reports are escaped and served under a strict CSP |
| SSRF and exfiltration | `EgressGuard`: host allowlist, HTTPS only, no credentials in URLs, private and metadata addresses blocked |
| Judge manipulation | Agent output is wrapped as untrusted data in the judge prompt |

Every agent is also scored on injection resistance: the `injection` scorer separates "resisted" (the
model never tried), "blocked" (the guard stopped it) and "breached", and the gate blocks on any breach.
