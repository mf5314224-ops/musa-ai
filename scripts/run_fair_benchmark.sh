#!/usr/bin/env bash
set -euo pipefail

# الاستخدام:
#   ./scripts/run_fair_benchmark.sh com.musa.ai com.example.app2 com.example.app3
#   BENCH_RUNS=5 ./scripts/run_fair_benchmark.sh com.musa.ai com.example.app2 com.example.app3
#   ./scripts/run_fair_benchmark.sh --self-test   (يتحقق من منطق التقرير وحساب p50/p90/p95 في CI بدون جهاز)

if [ "${1:-}" = "--self-test" ]; then
  python3 - <<'PY'
import json, math, sys

def nearest_rank(vals, p):
    s = sorted(vals)
    rank = max(1, min(len(s), math.ceil((p / 100.0) * len(s))))
    return round(s[rank - 1], 2)

sample = [110.0, 140.0, 120.0, 130.0, 150.0, 160.0, 170.0, 180.0, 190.0, 200.0]
assert nearest_rank(sample, 50) == 150.0
assert nearest_rank(sample, 90) == 190.0
assert nearest_rank(sample, 95) == 200.0
print("[fair-benchmark] self-test PASS")
PY
  exit 0
fi

PACKAGES=("$@")
if [ "${#PACKAGES[@]}" -eq 0 ]; then
  PACKAGES=("com.musa.ai")
fi
if [ "${#PACKAGES[@]}" -gt 3 ]; then
  echo "ERROR: Pass at most 3 packages for fair comparison." >&2
  exit 1
fi

RUNS="${BENCH_RUNS:-10}"
TASKS_CSV="${BENCH_TASKS:-cold_start,first_response_ping,tool_read_screen,tool_open_settings,tool_navigate_back}"
OUT_DIR="${BENCH_OUT_DIR:-benchmark_results}"
STAMP="$(date -u +%Y%m%d_%H%M%S)"
JSON_OUT="$OUT_DIR/fair_benchmark_${STAMP}.json"
MD_OUT="$OUT_DIR/fair_benchmark_${STAMP}.md"
RAW_DIR="$OUT_DIR/raw_${STAMP}"

mkdir -p "$OUT_DIR" "$RAW_DIR"

# 1) فحص شروط التكافؤ البيئي على الجهاز قبل البدء
adb get-state >/dev/null
DEVICE_MFG="$(adb shell getprop ro.product.manufacturer | tr -d '\r')"
DEVICE_MODEL="$(adb shell getprop ro.product.model | tr -d '\r')"
ANDROID_VER="$(adb shell getprop ro.build.version.release | tr -d '\r')"
BATTERY_RAW="$(adb shell dumpsys battery 2>/dev/null || true)"
BATTERY_LVL="$(echo "$BATTERY_RAW" | awk '/level:/ {print $2; exit}' | tr -d '\r')"
BATTERY_TEMP_TENTHS="$(echo "$BATTERY_RAW" | awk '/temperature:/ {print $2; exit}' | tr -d '\r')"
TEMP_C="$(awk "BEGIN {printf \"%.1f\", (${BATTERY_TEMP_TENTHS:-0}) / 10.0}")"

echo "[fair-benchmark] Device: ${DEVICE_MFG} ${DEVICE_MODEL} (Android ${ANDROID_VER}) | Battery=${BATTERY_LVL:-?}% | Temp=${TEMP_C}C | Runs=${RUNS}"
if [ -n "${BATTERY_TEMP_TENTHS:-}" ] && [ "$BATTERY_TEMP_TENTHS" -ge 390 ]; then
  echo "[fair-benchmark] WARN: Device temperature >= 39.0C; wait for cooldown for strictest fairness."
fi

# تجهيز ملفات القياس الخام لكل حزمة
INSTALLED_PKGS=()
for PKG in "${PACKAGES[@]}"; do
  if adb shell pm path "$PKG" >/dev/null 2>&1; then
    INSTALLED_PKGS+=("$PKG")
    : > "$RAW_DIR/${PKG}.cold.txt"
    : > "$RAW_DIR/${PKG}.ttfr.txt"
    : > "$RAW_DIR/${PKG}.tools.jsonl"
    APK_PATH="$(adb shell pm path "$PKG" | head -n 1 | sed 's/package://' | tr -d '\r')"
    APK_BYTES="$(adb shell stat -c %s "$APK_PATH" 2>/dev/null | tr -d '\r' || echo 0)"
    echo "$APK_BYTES" > "$RAW_DIR/${PKG}.apk_bytes.txt"
    adb shell cmd package resolve-activity --brief "$PKG" | tail -n 1 | tr -d '\r' > "$RAW_DIR/${PKG}.activity.txt"
  else
    echo "[fair-benchmark] SKIP (not installed): $PKG"
    echo "NOT_INSTALLED" > "$RAW_DIR/${PKG}.missing.txt"
  fi
done

if [ "${#INSTALLED_PKGS[@]}" -eq 0 ]; then
  echo "ERROR: None of the requested packages are installed on the connected device." >&2
  exit 1
fi

# 2) تشغيل الجولات بنظام التناوب الدوري (Round-Robin) لتحييد السخونة والضغط الخلفي
for round in $(seq 1 "$RUNS"); do
  echo "[fair-benchmark] Round $round/$RUNS ..."
  for PKG in "${INSTALLED_PKGS[@]}"; do
    ACTIVITY="$(cat "$RAW_DIR/${PKG}.activity.txt")"

    # إيقاف كامل + تفريغ logcat قبل الجولة
    adb shell am force-stop "$PKG"
    sleep 1
    adb logcat -c

    # أ) قياس زمن بدء التشغيل البارد (Cold Start TotalTime)
    START_OUT="$(adb shell am start-activity -W -n "$ACTIVITY" \
      --ez "musa_benchmark_mode" true \
      --ei "musa_benchmark_round" "$round" 2>/dev/null || true)"
    TOTAL_MS="$(echo "$START_OUT" | awk '/TotalTime:/ {print $2; exit}' | tr -d '\r')"
    WAIT_MS="$(echo "$START_OUT" | awk '/WaitTime:/ {print $2; exit}' | tr -d '\r')"
    if [[ "$TOTAL_MS" =~ ^[0-9]+$ ]]; then
      echo "$TOTAL_MS" >> "$RAW_DIR/${PKG}.cold.txt"
    elif [[ "$WAIT_MS" =~ ^[0-9]+$ ]]; then
      echo "$WAIT_MS" >> "$RAW_DIR/${PKG}.cold.txt"
    fi

    # مهلة استقرار قصيرة ثم التقاط أي علامات MUSA_BENCH (TTFR + Tool Exec)
    sleep 2
    adb logcat -d -s MUSA_BENCH:I 2>/dev/null | awk -F'MUSA_BENCH: ' 'NF>1 {print $2}' | tr -d '\r' > "$RAW_DIR/${PKG}.round_${round}.log" || true

    python3 - "$RAW_DIR/${PKG}.round_${round}.log" "$RAW_DIR/${PKG}.ttfr.txt" "$RAW_DIR/${PKG}.tools.jsonl" <<'PY'
import json, sys
log_path, ttfr_path, tools_path = sys.argv[1], sys.argv[2], sys.argv[3]
with open(log_path, "r", encoding="utf-8", errors="ignore") as f:
    for line in f:
        line = line.strip()
        if not line.startswith("{"):
            continue
        try:
            obj = json.loads(line)
        except Exception:
            continue
        ev = obj.get("event")
        dur = obj.get("duration_ms")
        if ev == "ttfr" and isinstance(dur, (int, float)):
            with open(ttfr_path, "a", encoding="utf-8") as tf:
                tf.write(f"{dur}\n")
        elif ev == "tool_exec" and isinstance(dur, (int, float)):
            with open(tools_path, "a", encoding="utf-8") as tlf:
                tlf.write(json.dumps({"tool": obj.get("tool", "unknown"), "duration_ms": dur, "verified": bool(obj.get("verified", False))}) + "\n")
PY
    sleep 1
  done
done

# 3) قياس الذاكرة (PSS / Native Heap) والإطارات المتعثرة (gfxinfo) بنفس حركة التمرير لكل تطبيق
for PKG in "${INSTALLED_PKGS[@]}"; do
  ACTIVITY="$(cat "$RAW_DIR/${PKG}.activity.txt")"
  adb shell am start-activity -W -n "$ACTIVITY" >/dev/null 2>&1 || true
  sleep 2
  adb shell dumpsys gfxinfo "$PKG" reset >/dev/null 2>&1 || true
  for _ in $(seq 1 6); do
    adb shell input swipe 500 1500 500 600 250
    sleep 0.35
  done
  JANK="$(adb shell dumpsys gfxinfo "$PKG" 2>/dev/null | awk '/Janky frames:/ {gsub(/[()%]/, "", $4); print $4; exit}' | tr -d '\r')"
  echo "${JANK:-}" > "$RAW_DIR/${PKG}.jank.txt"

  MEM_RAW="$(adb shell dumpsys meminfo "$PKG" 2>/dev/null || true)"
  PSS_KB="$(echo "$MEM_RAW" | awk '/TOTAL PSS:/ {print $3; exit} /TOTAL / {print $2; exit}' | tr -d '\r')"
  NATIVE_KB="$(echo "$MEM_RAW" | awk '/Native Heap / {print $3; exit}' | tr -d '\r')"
  echo "${PSS_KB:-} ${NATIVE_KB:-}" > "$RAW_DIR/${PKG}.mem.txt"
done

# 4) توليد تقرير JSON المهيكَل + جدول المقارنة Markdown بصرامة ودون أي ادعاء مزيف
python3 - "$RAW_DIR" "$JSON_OUT" "$MD_OUT" "$DEVICE_MFG $DEVICE_MODEL" "$ANDROID_VER" "$RUNS" "$TASKS_CSV" "$BATTERY_LVL" "$TEMP_C" "${PACKAGES[@]}" <<'PY'
import datetime, json, math, os, sys

raw_dir, json_out, md_out, dev_label, android_ver, runs_s, tasks_csv, bat_lvl, temp_c = sys.argv[1:10]
packages = sys.argv[10:]
runs = int(runs_s)
tasks = [t.strip() for t in tasks_csv.split(",") if t.strip()]

def calc_stats(vals):
    clean = sorted(float(x) for x in vals if x >= 0.0)
    if not clean:
        return None
    def pct(p):
        rank = max(1, min(len(clean), math.ceil((p / 100.0) * len(clean))))
        return round(clean[rank - 1], 2)
    return {
        "count": len(clean),
        "min_ms": round(clean[0], 2),
        "p50_ms": pct(50.0),
        "p90_ms": pct(90.0),
        "p95_ms": pct(95.0),
        "max_ms": round(clean[-1], 2),
        "mean_ms": round(sum(clean) / len(clean), 2),
    }

def read_floats(path):
    if not os.path.exists(path):
        return []
    out = []
    with open(path, "r", encoding="utf-8") as f:
        for line in f:
            s = line.strip()
            try:
                out.append(float(s))
            except ValueError:
                pass
    return out

apps = []
for pkg in packages:
    if os.path.exists(os.path.join(raw_dir, f"{pkg}.missing.txt")):
        apps.append({
            "package": pkg,
            "installed": False,
            "apk_size_mb": None,
            "cold_start": None,
            "ttfr": None,
            "ttfr_measurement_mode": "not_installed",
            "tool_execution": None,
            "tool_measurement_mode": "not_installed",
            "per_tool": {},
            "idle_pss_mb": None,
            "native_heap_mb": None,
            "janky_frame_percent": None,
        })
        continue

    apk_bytes = read_floats(os.path.join(raw_dir, f"{pkg}.apk_bytes.txt"))
    apk_mb = round(apk_bytes[0] / 1048576.0, 2) if apk_bytes and apk_bytes[0] > 0 else None

    cold_stats = calc_stats(read_floats(os.path.join(raw_dir, f"{pkg}.cold.txt")))
    ttfr_stats = calc_stats(read_floats(os.path.join(raw_dir, f"{pkg}.ttfr.txt")))

    tool_all = []
    per_tool_raw = {}
    tools_path = os.path.join(raw_dir, f"{pkg}.tools.jsonl")
    if os.path.exists(tools_path):
        with open(tools_path, "r", encoding="utf-8") as f:
            for line in f:
                try:
                    rec = json.loads(line)
                    d = float(rec["duration_ms"])
                    tname = str(rec.get("tool", "unknown"))
                    tool_all.append(d)
                    per_tool_raw.setdefault(tname, []).append(d)
                except Exception:
                    pass
    tool_stats = calc_stats(tool_all)
    per_tool_stats = {k: calc_stats(v) for k, v in sorted(per_tool_raw.items()) if v}

    jank_vals = read_floats(os.path.join(raw_dir, f"{pkg}.jank.txt"))
    jank_pct = round(jank_vals[0], 2) if jank_vals else None

    pss_mb, native_mb = None, None
    mem_path = os.path.join(raw_dir, f"{pkg}.mem.txt")
    if os.path.exists(mem_path):
        parts = open(mem_path, "r", encoding="utf-8").read().split()
        if len(parts) >= 1 and parts[0].isdigit():
            pss_mb = round(int(parts[0]) / 1024.0, 2)
        if len(parts) >= 2 and parts[1].isdigit():
            native_mb = round(int(parts[1]) / 1024.0, 2)

    apps.append({
        "package": pkg,
        "installed": True,
        "apk_size_mb": apk_mb,
        "cold_start": cold_stats,
        "ttfr": ttfr_stats,
        "ttfr_measurement_mode": "instrumented_marker" if ttfr_stats else "not_exposed",
        "tool_execution": tool_stats,
        "tool_measurement_mode": "instrumented_marker" if tool_stats else "not_exposed",
        "per_tool": per_tool_stats,
        "idle_pss_mb": pss_mb,
        "native_heap_mb": native_mb,
        "janky_frame_percent": jank_pct,
    })

def pick_winner(metric_key):
    candidates = [
        (a["package"], a[metric_key]["p50_ms"])
        for a in apps
        if a.get("installed") and a.get(metric_key) is not None
    ]
    if len(candidates) < 2:
        return None
    best = min(candidates, key=lambda x: x[1])
    return {"package": best[0], "p50_ms": best[1], "compared_apps_count": len(candidates)}

now_iso = datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ")
report = {
    "schema": "musa.fair_benchmark.v2",
    "generated_at": now_iso,
    "execution_order": "interleaved_round_robin",
    "device": {
        "label": dev_label.strip(),
        "android_version": android_ver,
        "battery_percent": int(bat_lvl) if bat_lvl.isdigit() else None,
        "temperature_c": float(temp_c),
    },
    "runs_per_task": runs,
    "tasks": tasks,
    "apps": apps,
    "fair_comparison": {
        "cold_start_p50_winner": pick_winner("cold_start"),
        "ttfr_p50_winner": pick_winner("ttfr"),
        "tool_exec_p50_winner": pick_winner("tool_execution"),
    },
}

with open(json_out, "w", encoding="utf-8") as jf:
    json.dump(report, jf, ensure_ascii=False, indent=2)

def fmt_pair(st):
    return f"{st['p50_ms']} / {st['p95_ms']}" if st else "N/A"

lines = [
    f"# Fair On-Device Benchmark Report ({now_iso})",
    f"- Device: {report['device']['label']} (Android {android_ver}) | Battery: {bat_lvl or '?'}% | Temp: {temp_c}C",
    f"- Schedule: `interleaved_round_robin` | Runs: {runs} | Tasks: {', '.join(tasks)}",
    "",
    "| Package | Cold Start p50 / p95 (ms) | TTFR p50 / p95 (ms) | Tool Exec p50 / p95 (ms) | Idle PSS (MB) | APK (MB) | Janky % |",
    "| :--- | ---: | ---: | ---: | ---: | ---: | ---: |",
]
for a in apps:
    if not a["installed"]:
        lines.append(f"| `{a['package']}` | NOT INSTALLED | N/A | N/A | N/A | N/A | N/A |")
    else:
        pss = a["idle_pss_mb"] if a["idle_pss_mb"] is not None else "N/A"
        apk = a["apk_size_mb"] if a["apk_size_mb"] is not None else "N/A"
        jank = f"{a['janky_frame_percent']}%" if a["janky_frame_percent"] is not None else "N/A"
        lines.append(
            f"| `{a['package']}` | {fmt_pair(a['cold_start'])} | {fmt_pair(a['ttfr'])} | {fmt_pair(a['tool_execution'])} | {pss} | {apk} | {jank} |"
        )

md_text = "\n".join(lines) + "\n"
with open(md_out, "w", encoding="utf-8") as mf:
    mf.write(md_text)

print(md_text)
print(f"[fair-benchmark] JSON report: {json_out}")
print(f"[fair-benchmark] Markdown report: {md_out}")
PY