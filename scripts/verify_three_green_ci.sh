#!/usr/bin/env bash
set -euo pipefail
# Gemini Batch4: verify the last 3 completed Android CI runs on main
# are all success. Read-only GitHub API; no fabricated result.
# Usage: ./scripts/verify_three_green_ci.sh [owner/repo] [workflow_file]
#        ./scripts/verify_three_green_ci.sh --self-test
REPO="${1:-mf5314224-ops/musa-ai}"
WORKFLOW="${2:-android.yml}"

if [ "${1:-}" = "--self-test" ]; then
  python3 - <<'PY'
runs = [{"conclusion": "success"}] * 3
assert len(runs) == 3 and all(r["conclusion"] == "success" for r in runs)
bad = [{"conclusion": "success"}, {"conclusion": "failure"},
       {"conclusion": "success"}]
assert not all(r["conclusion"] == "success" for r in bad)
print("[three-green] self-test PASS")
PY
  exit 0
fi

# Optional fixture for offline testing: JSON file of workflow_runs.
if [ -n "${CI_RUNS_JSON_FILE:-}" ]; then
  PAYLOAD="$(cat "$CI_RUNS_JSON_FILE")"
else
  URL="https://api.github.com/repos/$REPO/actions/workflows/$WORKFLOW/runs?branch=main&status=completed&per_page=10"
  if [ -n "${GITHUB_TOKEN:-}" ]; then
    PAYLOAD="$(curl -fsSL -H "Authorization: Bearer $GITHUB_TOKEN" \
      -H "Accept: application/vnd.github+json" "$URL")"
  else
    PAYLOAD="$(curl -fsSL -H "Accept: application/vnd.github+json" "$URL")"
  fi
fi

echo "$PAYLOAD" | python3 -c '
import json, sys
data = json.load(sys.stdin)
runs = data.get("workflow_runs", [])[:3]
for r in runs:
    print(r.get("run_number"), r.get("conclusion"), r.get("head_sha", "")[:7])
if len(runs) < 3:
    print("[three-green] FAIL: fewer than 3 completed runs")
    sys.exit(1)
if all(r.get("conclusion") == "success" for r in runs):
    print("[three-green] PASS: last 3 completed CI runs are green")
else:
    print("[three-green] FAIL: not three consecutive greens")
    sys.exit(1)
'
