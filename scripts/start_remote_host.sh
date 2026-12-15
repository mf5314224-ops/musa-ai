#!/usr/bin/env bash
# Start the musa.remote.v2 reference host (Gemini Batch 1 f11, adapted:
# repo-root-relative app dir so it works from any cwd, PYTHON_BIN
# override for venv/CI; token lines reconstructed — the downloaded f11
# block had them redacted/mangled — using an ephemeral generated token,
# never a hardcoded secret).
set -euo pipefail

HOST="${MUSA_HOST_BIND:-127.0.0.1}"
PORT="${MUSA_HOST_PORT:-18090}"
PYTHON_BIN="${PYTHON_BIN:-python3}"
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

if [ -z "${MUSA_HOST_TOKEN:-}" ]; then
  MUSA_HOST_TOKEN="$("$PYTHON_BIN" -c 'import secrets; print(secrets.token_urlsafe(32))')"
  export MUSA_HOST_TOKEN
  echo "[musa-host] Generated ephemeral session token (copy into Remote Host Token field — never commit):"
  echo "MUSA_HOST_TOKEN=$MUSA_HOST_TOKEN"
fi

echo "[musa-host] Starting musa.remote.v2 server on http://${HOST}:${PORT} ..."
exec "$PYTHON_BIN" -m uvicorn main:app \
  --app-dir "$ROOT/server/musa_remote_host" \
  --host "$HOST" \
  --port "$PORT" \
  --log-level warning
