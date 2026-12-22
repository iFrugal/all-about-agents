#!/usr/bin/env bash
# The platform gating itself in CI: runs the offline demo and checks that each gate decided as designed.
# Expected exit codes, in order: quiet canary passes (0), the silent model swap is caught (1), the regressing
# prompt change is blocked (1), the injection pack passes on the released model (0) and blocks the leaky one (1).
set -uo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
OUT="${1:-$ROOT/target/self-check}"
mkdir -p "$OUT"
LOG="$OUT/demo.log"
bash "$ROOT/scripts/demo.sh" "$OUT/work" >"$LOG" 2>&1
GOT="$(grep -o 'exit code [0-9]*' "$LOG" | awk '{print $3}' | tr '\n' ' ' | sed 's/ $//')"
WANT="0 1 1 0 1"
if [[ "$GOT" != "$WANT" ]]; then
  echo "::error::Self-check gates decided '$GOT', expected '$WANT'. See $LOG"
  cat "$LOG"
  exit 1
fi
cp -r "$OUT/work/ws/reports" "$OUT/reports"
echo "Self-check passed: gates decided $GOT as designed. Reports in $OUT/reports"
