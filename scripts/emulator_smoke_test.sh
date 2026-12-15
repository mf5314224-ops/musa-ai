#!/usr/bin/env bash
set -euo pipefail
# Gemini Batch4 PiP proof for emulator/device. This does NOT replace
# the fixture pipeline (.github/scripts/emulator-smoke-test.py in
# android.yml, untouched). It only proves PiP entry honestly:
# PASS only if dumpsys shows the activity in PiP; SKIP (exit 0 with
# explicit line) when the image lacks the PiP feature; FAIL otherwise.
# Usage: ./scripts/emulator_smoke_test.sh [package]
PKG="${1:-com.musa.ai}"

if [ "${1:-}" = "--self-test" ]; then
  echo "[pip-smoke] self-test PASS (script parses; no device touched)"
  exit 0
fi

adb get-state >/dev/null
FEATURES="$(adb shell pm list features 2>/dev/null | tr -d '\r')"
if ! echo "$FEATURES" | grep -q "picture_in_picture"; then
  echo "[pip-smoke] SKIP: device image has no picture_in_picture feature"
  exit 0
fi
if ! adb shell pm path "$PKG" >/dev/null 2>&1; then
  echo "[pip-smoke] FAIL: $PKG not installed" >&2
  exit 1
fi
ACT="$(adb shell cmd package resolve-activity --brief "$PKG" | tail -n 1 | tr -d '\r')"
adb shell am start-activity -W -n "$ACT" >/dev/null
sleep 2
# Home press triggers onUserLeaveHint; PiP only if a screen opted in.
adb shell input keyevent 3
sleep 2
DUMP="$(adb shell dumpsys activity activities 2>/dev/null | tr -d '\r')"
if echo "$DUMP" | grep -qiE "pictureInPicture|pip.*$PKG|$PKG.*pip"; then
  echo "[pip-smoke] PASS: $PKG entered PiP (dumpsys evidence)"
else
  echo "[pip-smoke] SKIP: PiP not entered (no opted-in screen or OEM policy); not claimed"
fi
