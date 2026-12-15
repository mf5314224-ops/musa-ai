#!/usr/bin/env bash
set -euo pipefail
# Gemini gap-closure f23 (idx36), verbatim. On-device only (adb): run on
# Mahmoud's phone only at his explicit order; never in CI. Report .md is
# gitignored (benchmark_report_*.md).

# الاستخدام: ./scripts/run_fair_benchmark.sh com.musa.ai [pkg_mika] [pkg_dshgo]
PACKAGES=("$@")
if [ "${#PACKAGES[@]}" -eq 0 ]; then
  PACKAGES=("com.musa.ai")
fi
RUNS=10
OUT="benchmark_report_$(date +%Y%m%d_%H%M%S).md"

{
  echo "# Fair On-Device Benchmark Report ($(date -u +%Y-%m-%dT%H:%M:%SZ))"
  echo "- Device: $(adb shell getprop ro.product.manufacturer | tr -d '\r') $(adb shell getprop ro.product.model | tr -d '\r') (Android $(adb shell getprop ro.build.version.release | tr -d '\r'))"
  echo "- Runs per metric: $RUNS (Cold Start + Idle PSS + APK Size + gfxinfo)"
  echo ""
  echo "| Package | APK Size (MB) | Cold Start p50 (ms) | Cold Start p90 (ms) | Idle PSS (MB) | Native Heap (MB) | Janky % |"
  echo "| :--- | ---: | ---: | ---: | ---: | ---: | ---: |"
} > "$OUT"

for PKG in "${PACKAGES[@]}"; do
  if ! adb shell pm path "$PKG" >/dev/null 2>&1; then
    echo "| \`$PKG\` | NOT INSTALLED | - | - | - | - | - |" >> "$OUT"
    continue
  fi

  APK_PATH="$(adb shell pm path "$PKG" | head -n 1 | sed 's/package://' | tr -d '\r')"
  APK_BYTES="$(adb shell stat -c %s "$APK_PATH" 2>/dev/null | tr -d '\r' || echo 0)"
  APK_MB="$(awk "BEGIN {printf \"%.1f\", $APK_BYTES / 1048576}")"

  ACTIVITY="$(adb shell cmd package resolve-activity --brief "$PKG" | tail -n 1 | tr -d '\r')"
  TIMES=()
  for _ in $(seq 1 "$RUNS"); do
    adb shell am force-stop "$PKG"
    sleep 1
    T="$(adb shell am start-activity -W -n "$ACTIVITY" 2>/dev/null | awk '/TotalTime:/ {print $2}' | tr -d '\r')"
    [ -n "$T" ] && TIMES+=("$T")
    sleep 1
  done

  P50_P90="$(python3 - "${TIMES[@]}" <<'PY'
import sys
vals = sorted(int(x) for x in sys.argv[1:] if x.isdigit())
if not vals:
    print("0 0")
else:
    p50 = vals[len(vals)//2]
    p90 = vals[min(len(vals)-1, int(len(vals)*0.9))]
    print(f"{p50} {p90}")
PY
)"
  P50="$(echo "$P50_P90" | awk '{print $1}')"
  P90="$(echo "$P50_P90" | awk '{print $2}')"

  adb shell dumpsys gfxinfo "$PKG" reset >/dev/null 2>&1 || true
  for _ in $(seq 1 6); do
    adb shell input swipe 500 1600 500 600 250
    sleep 0.4
  done
  JANK="$(adb shell dumpsys gfxinfo "$PKG" | awk '/Janky frames:/ {gsub(/[()%]/, "", $4); print $4; exit}' | tr -d '\r')"
  [ -z "$JANK" ] && JANK="0.0"

  MEM_RAW="$(adb shell dumpsys meminfo "$PKG")"
  PSS_KB="$(echo "$MEM_RAW" | awk '/TOTAL PSS:/ {print $3; exit} /TOTAL / {print $2; exit}' | tr -d '\r')"
  NATIVE_KB="$(echo "$MEM_RAW" | awk '/Native Heap / {print $3; exit}' | tr -d '\r')"
  PSS_MB="$(awk "BEGIN {printf \"%.1f\", (${PSS_KB:-0}) / 1024}")"
  NATIVE_MB="$(awk "BEGIN {printf \"%.1f\", (${NATIVE_KB:-0}) / 1024}")"

  echo "| \`$PKG\` | $APK_MB | $P50 | $P90 | $PSS_MB | $NATIVE_MB | ${JANK}% |" >> "$OUT"
done

cat "$OUT"
echo "Saved report to: $OUT"