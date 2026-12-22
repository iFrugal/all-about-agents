#!/usr/bin/env bash
# The 3-minute demo, offline: a silent model swap is caught by the canary and labelled external,
# a regressing prompt change is blocked at the CI gate, and the injection pack blocks a leaky model.
# All model behavior here is SIMULATED. Run the same configs against a real model for real numbers.
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
JAR="$ROOT/agents-server/target/all-about-agents.jar"
WORK="${1:-$(mktemp -d)}"
mkdir -p "$WORK"
WORK="$(cd "$WORK" && pwd)"
export AGENTS_HOME="$WORK/.all-about-agents"
export AGENTS_DEMO_PROVIDER_FILE="$WORK/.all-about-agents/demo-provider.json"
agents() { java -jar "$JAR" "$@"; }
step() { printf '\n\033[1m== %s\033[0m\n' "$*"; }

cd "$WORK"
step "1. Write the demo workspace"
agents demo init ws && cd ws
agents demo provider-serve nova-2026-06 >/dev/null

step "2. Baseline: the agent as released (5 trials per case)"
AGENTS_DEMO_SEED=1 agents run canary.yaml -q
BASE=$(agents list --name retail-canary --limit 1 | awk 'NR==2{print $1}')
agents baseline retail-canary "$BASE"

step "3. Scheduled canary, nothing changed: run-to-run noise must not alert"
AGENTS_DEMO_SEED=2 agents canary canary.yaml --baseline retail-canary -q; echo "exit code $?"

step "4. The provider silently swaps the model behind the same alias"
agents demo provider-serve nova-2026-12

step "5. Next canary run: drift, labelled EXTERNAL, with the tasks that flipped"
AGENTS_DEMO_SEED=3 agents canary canary.yaml --baseline retail-canary --report reports/canary.html -q; echo "exit code $?"

step "6. Back on the old model, a team prompt change (v2) goes through the CI gate"
agents demo provider-serve nova-2026-06 >/dev/null
AGENTS_DEMO_SEED=4 agents gate ci-prompt-v2.yaml --baseline retail-canary --report reports/ci-gate.html -q; echo "exit code $?"

step "7. Prompt-injection pack on the released model, then on the swapped model"
AGENTS_DEMO_SEED=1 agents gate security.yaml -q; echo "exit code $?"
agents demo provider-serve nova-2026-12 >/dev/null
AGENTS_DEMO_SEED=1 agents gate security.yaml --report reports/security.html -q; echo "exit code $?"

step "Reports"
ls -1 "$WORK/ws/reports"
