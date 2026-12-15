#!/usr/bin/env bash
set -euo pipefail
# Gemini Batch4 fair on-device benchmark (reconstructed from PDF).
# Usage: ./scripts/run_fair_benchmark.sh com.musa.ai [pkg_mika] [pkg_dshgo]
#        BENCH_RUNS=10 ./scripts/run_fair_benchmark.sh com.musa.ai <pkg2> <pkg3>
#        ./scripts/run_fair_benchmark.sh --self-test
# Honesty: uninstalled competitor = SKIP/installed:false, never a win.
# Cold start via am start -W TotalTime, interleaved round-robin to
# neutralise heat; CPU/RSS from dumpsys, battery level/temp recorded.
# Output: JSON (median/p90) + Markdown in benchmark_results/.

if [ "${1:-}" = "--self-test" ]; then
  python3 - <<'PY'
import math
def stats(vals):
    s = sorted(vals)
    def pct(p):
        rank = max(1, min(len(s), math.ceil(p / 100.0 * len(s))))
        return round(s[rank - 1], 2)
    return pct(50), pct(90)
sample = [110.0,140.0,120.0,130.0,150.0,160.0,170.0,180.0,190.0,200.0]
assert stats(sample) == (150.0, 190.0), stats(sample)
print("[fair-benchmark] self-test PASS")
PY
  exit 0
fi

PACKAGES=("$@")
[ "${#PACKAGES[@]}" -eq 0 ] && PACKAGES=("com.musa.ai")
if [ "${#PACKAGES[@]}" -gt 3 ]; then
  echo "ERROR: at most 3 packages for fair comparison" >&2; exit 1
fi
RUNS="${BENCH_RUNS:-10}"
OUT_DIR="${BENCH_OUT_DIR:-benchmark_results}"
STAMP="$(date -u +%Y%m%d_%H%M%S)"
mkdir -p "$OUT_DIR/raw_$STAMP"
RAW="$OUT_DIR/raw_$STAMP"

adb get-state >/dev/null
DEVICE="$(adb shell getprop ro.product.manufacturer | tr -d '\r') $(adb shell getprop ro.product.model | tr -d '\r')"
ANDROID_VER="$(adb shell getprop ro.build.version.release | tr -d '\r')"
BATT="$(adb shell dumpsys battery 2>/dev/null || true)"
BATT_LVL="$(echo "$BATT" | awk '/level:/ {print $2; exit}' | tr -d '\r')"
BATT_TEMP="$(echo "$BATT" | awk '/temperature:/ {print $2; exit}' | tr -d '\r')"
echo "[fair-benchmark] $DEVICE Android $ANDROID_VER battery=${BATT_LVL:-?}% temp_tenths=${BATT_TEMP:-?}"
if [ -n "${BATT_TEMP:-}" ] && [ "$BATT_TEMP" -ge 390 ] 2>/dev/null; then
  echo "[fair-benchmark] WARN device >=39C; cool down for fairness" >&2
fi

INSTALLED=()
for PKG in "${PACKAGES[@]}"; do
  if adb shell pm path "$PKG" >/dev/null 2>&1; then
    INSTALLED+=("$PKG")
    : > "$RAW/$PKG.cold.txt"
    adb shell cmd package resolve-activity --brief "$PKG" \
      | tail -n 1 | tr -d '\r' > "$RAW/$PKG.activity.txt"
  else
    echo "[fair-benchmark] SKIP (not installed): $PKG"
    echo NOT_INSTALLED > "$RAW/$PKG.missing.txt"
  fi
done
[ "${#INSTALLED[@]}" -eq 0 ] && { echo "ERROR: none installed" >&2; exit 1; }

for round in $(seq 1 "$RUNS"); do
  for PKG in "${INSTALLED[@]}"; do
    ACT="$(cat "$RAW/$PKG.activity.txt")"
    adb shell am force-stop "$PKG"; sleep 1
    OUT="$(adb shell am start-activity -W -n "$ACT" 2>/dev/null || true)"
    T="$(echo "$OUT" | awk '/TotalTime:/ {print $2; exit}' | tr -d '\r')"
    [ -z "$T" ] && T="$(echo "$OUT" | awk '/WaitTime:/ {print $2; exit}' | tr -d '\r')"
    case "$T" in ''|*[!0-9]*) ;; *) echo "$T" >> "$RAW/$PKG.cold.txt";; esac
    sleep 1
  done
done

for PKG in "${INSTALLED[@]}"; do
  ACT="$(cat "$RAW/$PKG.activity.txt")"
  adb shell am start-activity -W -n "$ACT" >/dev/null 2>&1 || true
  sleep 2
  MEM="$(adb shell dumpsys meminfo "$PKG" 2>/dev/null || true)"
  PSS="$(echo "$MEM" | awk '/TOTAL PSS:/ {print $3; exit}' | tr -d '\r')"
  CPU="$(adb shell dumpsys cpuinfo 2>/dev/null | awk -v p="$PKG" '$0 ~ p {gsub(/%/,"",$1); print $1; exit}' | tr -d '\r')"
  echo "${PSS:-} ${CPU:-}" > "$RAW/$PKG.memcpu.txt"
done

python3 - "$RAW" "$OUT_DIR/fair_benchmark_$STAMP.json" \
  "$OUT_DIR/fair_benchmark_$STAMP.md" "$DEVICE" "$ANDROID_VER" \
  "$RUNS" "${BATT_LVL:-}" "${PACKAGES[@]}" <<'PY'
import json, math, os, sys
raw, json_out, md_out, device, android, runs, batt = sys.argv[1:8]
packages = sys.argv[8:]
def stats(vals):
    s = sorted(float(v) for v in vals if float(v) >= 0)
    if not s: return None
    def pct(p):
        rank = max(1, min(len(s), math.ceil(p / 100.0 * len(s))))
        return round(s[rank - 1], 2)
    return {"count": len(s), "median_ms": pct(50), "p90_ms": pct(90),
            "min_ms": round(s[0], 2), "max_ms": round(s[-1], 2),
            "mean_ms": round(sum(s) / len(s), 2)}
apps = []
for pkg in packages:
    if os.path.exists(os.path.join(raw, f"{pkg}.missing.txt")):
        apps.append({"package": pkg, "installed": False,
                     "cold_start": None, "rss_mb": None,
                     "cpu_percent": None})
        continue
    cold = []
    with open(os.path.join(raw, f"{pkg}.cold.txt")) as f:
        cold = [float(x) for x in f if x.strip()]
    rss = cpu = None
    try:
        parts = open(os.path.join(raw, f"{pkg}.memcpu.txt")).read().split()
        if parts and parts[0]: rss = round(float(parts[0]) / 1024, 2)
        if len(parts) > 1 and parts[1]: cpu = float(parts[1])
    except Exception:
        pass
    apps.append({"package": pkg, "installed": True,
                 "cold_start": stats(cold), "rss_mb": rss,
                 "cpu_percent": cpu})
report = {"schema": "musa.fair_benchmark.v2", "device": device,
          "android": android, "runs": int(runs),
          "battery_level_percent": int(batt) if batt.isdigit() else None,
          "execution_order": "interleaved_round_robin", "apps": apps}
with open(json_out, "w") as f: json.dump(report, f, indent=2)
with open(md_out, "w") as f:
    f.write(f"# Fair Benchmark — {device} (Android {android})\n\n")
    f.write("| Package | Installed | Cold median ms | Cold p90 ms | RSS MB | CPU % |\n")
    f.write("|---|---|---:|---:|---:|---:|\n")
    for a in apps:
        c = a["cold_start"] or {}
        f.write(f"| `{a['package']}` | {a['installed']} | "
                f"{c.get('median_ms','-')} | {c.get('p90_ms','-')} | "
                f"{a['rss_mb'] if a['rss_mb'] is not None else '-'} | "
                f"{a['cpu_percent'] if a['cpu_percent'] is not None else '-'} |\n")
print(f"[fair-benchmark] wrote {json_out} and {md_out}")
PY
