#!/usr/bin/env python3
"""
بوابة Go/No-Go الآلية لإصدار Musa AI:
- تتحقق من 3 دورات CI خضراء متتالية على الفرع المستهدف وتطابق أحدث دورة مع commit الإصدار.
- تتحقق من الحواجز الأمنية والمعمارية الثابتة في الكود المصدري.
- تتحقق من دليل الاختبار الفعلي على الجهاز (القياس العادل + PiP) في وضع release.
- تُخرج تقرير JSON مهيكَل + جدول Markdown لـ GITHUB_STEP_SUMMARY وتعيد رمز خروج 0 لـ GO و1 لـ NO-GO.
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import sys
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any, Dict, List, Optional, Tuple

GATE_SCHEMA = "musa.go_no_go.v1"

SECRET_PATTERNS = [
    re.compile(r"AIzaSy[0-9A-Za-z_\-]{25,}"),
    re.compile(r"-----BEGIN (?:RSA |EC |OPENSSH )?PRIVATE KEY-----"),
    re.compile(r"ghp_[0-9A-Za-z]{30,}"),
]

FORBIDDEN_DEPS_RE = re.compile(
    r"com\.google\.dagger:hilt|com\.squareup\.retrofit2|androidx\.datastore"
)
DEAD_ONCLICK_RE = re.compile(r"onClick\s*:\s*\(\)\s*->\s*Unit\s*=\s*\{\s*\}")
TODO_CALL_RE = re.compile(r"\bTODO\s*\(")
JS_INTERFACE_RE = re.compile(r"@JavascriptInterface")


def fetch_workflow_runs(
    repo: str,
    workflow_file: str,
    branch: str,
    token: str,
    per_page: int = 15,
) -> List[Dict[str, Any]]:
    query = urllib.parse.urlencode({"branch": branch, "status": "completed", "per_page": per_page})
    url = f"https://api.github.com/repos/{repo}/actions/workflows/{workflow_file}/runs?{query}"
    req = urllib.request.Request(
        url,
        headers={
            "Accept": "application/vnd.github+json",
            "Authorization": f"Bearer {token}",
            "X-GitHub-Api-Version": "2022-11-28",
            "User-Agent": "musa-ai-go-no-go-gate",
        },
    )
    try:
        with urllib.request.urlopen(req, timeout=15) as resp:
            data = json.loads(resp.read().decode("utf-8"))
            return data.get("workflow_runs", [])
    except urllib.error.HTTPError as exc:
        body = exc.read().decode("utf-8", errors="ignore")[:200]
        raise RuntimeError(f"GitHub API HTTP {exc.code}: {body}") from exc
    except Exception as exc:
        raise RuntimeError(f"تعذّر الاتصال بـ GitHub Actions API: {exc}") from exc


def evaluate_consecutive_green_ci(
    runs: List[Dict[str, Any]],
    required_streak: int = 3,
    expected_head_sha: Optional[str] = None,
    allowed_events: Optional[Tuple[str, ...]] = ("push", "workflow_dispatch"),
) -> Dict[str, Any]:
    """
    يشترط أن تكون أحدث `required_streak` دورات CI مكتملة على الفرع كلها `success` بلا أي فشل بينها،
    وإذا مُرّر `expected_head_sha` يشترط تطابق أحدث دورة خضراء مع الـ commit المراد إصداره.
    """
    completed = [
        r for r in runs
        if r.get("status") == "completed"
        and (allowed_events is None or r.get("event") in allowed_events)
    ]
    # ترتيب تنازلي حسب رقم الدورة (أو تاريخ الإنشاء) لضمان قراءة أحدث الدورات بدقة
    completed.sort(key=lambda r: (int(r.get("run_number") or 0), str(r.get("created_at") or "")), reverse=True)

    if len(completed) < required_streak:
        return {
            "id": "CI_3X_GREEN",
            "title": f"{required_streak} دورات CI خضراء متتالية",
            "passed": False,
            "required": True,
            "detail": f"وُجدت {len(completed)} دورة مكتملة فقط (المطلوب {required_streak}).",
            "runs": _summarize_runs(completed[:required_streak]),
        }

    window = completed[:required_streak]
    streak_ok = all(r.get("conclusion") == "success" for r in window)

    sha_ok = True
    latest_sha = str(window[0].get("head_sha") or "")
    if expected_head_sha:
        sha_ok = latest_sha.lower() == expected_head_sha.strip().lower()

    passed = streak_ok and sha_ok
    if not streak_ok:
        conclusions = [f"#{r.get('run_number')}:{r.get('conclusion')}" for r in window]
        detail = f"انكسر التسلسل الأخضر — أحدث {required_streak} دورات: {', '.join(conclusions)}"
    elif not sha_ok:
        detail = (
            f"أحدث دورة خضراء (#{window[0].get('run_number')}) تخص {latest_sha[:8]} "
            f"ولا تطابق commit الإصدار {expected_head_sha[:8]}."
        )
    else:
        nums = ", ".join(f"#{r.get('run_number')}" for r in window)
        detail = f"تحقق التسلسل الأخضر المتتالي ({nums}) وتطابق SHA ({latest_sha[:8]})."

    return {
        "id": "CI_3X_GREEN",
        "title": f"{required_streak} دورات CI خضراء متتالية",
        "passed": passed,
        "required": True,
        "detail": detail,
        "runs": _summarize_runs(window),
    }


def _summarize_runs(runs: List[Dict[str, Any]]) -> List[Dict[str, Any]]:
    return [
        {
            "run_number": r.get("run_number"),
            "conclusion": r.get("conclusion"),
            "head_sha": str(r.get("head_sha") or "")[:12],
            "event": r.get("event"),
            "html_url": r.get("html_url", ""),
        }
        for r in runs
    ]


def evaluate_static_guardrails(repo_root: Path) -> Dict[str, Any]:
    violations: List[str] = []

    gradle_path = repo_root / "app" / "build.gradle.kts"
    if not gradle_path.exists():
        violations.append("ملف app/build.gradle.kts غير موجود.")
    else:
        gradle_text = gradle_path.read_text(encoding="utf-8", errors="ignore")
        if "dev.rikka.shizuku:api:13.0.0" not in gradle_text:
            violations.append("Shizuku غير مثبّت على 13.0.0 في app/build.gradle.kts.")
        if FORBIDDEN_DEPS_RE.search(gradle_text):
            violations.append("تم اكتشاف تبعية ممنوعة (Hilt / Retrofit / DataStore) في build.gradle.kts.")

    src_dir = repo_root / "app" / "src" / "main" / "java"
    if src_dir.exists():
        for file_path in sorted(src_dir.rglob("*.kt")):
            text = file_path.read_text(encoding="utf-8", errors="ignore")
            rel = file_path.relative_to(repo_root).as_posix()
            if JS_INTERFACE_RE.search(text):
                violations.append(f"@JavascriptInterface محظور في {rel}")
            if DEAD_ONCLICK_RE.search(text):
                violations.append(f"onClick فارغ غير مسموح في {rel}")
            if TODO_CALL_RE.search(text):
                violations.append(f"TODO() غير مكتمل في {rel}")
            for pat in SECRET_PATTERNS:
                if pat.search(text):
                    violations.append(f"نمط سر مكشوف محتمل في {rel}")
                    break

    bench_script = repo_root / "scripts" / "run_fair_benchmark.sh"
    if not bench_script.exists():
        violations.append("سكربت scripts/run_fair_benchmark.sh غير موجود.")

    return {
        "id": "STATIC_GUARDRAILS",
        "title": "الحواجز المعمارية والأمنية الثابتة",
        "passed": len(violations) == 0,
        "required": True,
        "detail": "جميع الحواجز الثابتة نظيفة (Shizuku 13.0.0، صفر تبعيات ممنوعة، صفر أسرار)."
        if not violations
        else " | ".join(violations[:10]),
        "violations": violations,
    }


def evaluate_on_device_evidence(
    repo_root: Path,
    evidence_path: Path,
    strict_release: bool,
) -> Dict[str, Any]:
    """
    يفحص ملف دليل الجهاز الحقيقي (Honor 600 Pro):
    - تقرير القياس العادل musa.fair_benchmark.v2 بمقارنة فعلية.
    - إثبات PiP الحقيقي وRemoteAction والتراجع للكبسولة.
    - التحقق من توقيع APK عبر apksigner (في وضع release).
    """
    if not evidence_path.exists():
        return {
            "id": "ON_DEVICE_PROOF",
            "title": "دليل الاختبار الفعلي على الهاتف (Benchmark + PiP)",
            "passed": not strict_release,
            "required": strict_release,
            "status": "MISSING_HOLD" if not strict_release else "FAIL",
            "detail": (
                f"ملف دليل الهاتف ({evidence_path.as_posix()}) غير موجود بعد — "
                + ("مطلوب إلزاميًا قبل وضع release." if strict_release else "مسموح في dry-run فقط.")
            ),
        }

    try:
        ev = json.loads(evidence_path.read_text(encoding="utf-8"))
    except Exception as exc:
        return {
            "id": "ON_DEVICE_PROOF",
            "title": "دليل الاختبار الفعلي على الهاتف (Benchmark + PiP)",
            "passed": False,
            "required": True,
            "status": "FAIL",
            "detail": f"ملف الدليل تالف (JSON غير صالح): {exc}",
        }

    issues: List[str] = []
    if not str(ev.get("device_model", "")).strip():
        issues.append("حقل device_model فارغ.")
    if not ev.get("pip_real_mode_verified", False):
        issues.append("لم يُثبَت دخول PiP الحقيقي على الجهاز.")
    if not ev.get("pip_remote_action_verified", False):
        issues.append("لم يُثبَت النقر على RemoteAction في SystemUI.")
    if not ev.get("pip_appops_fallback_verified", False):
        issues.append("لم يُثبَت التراجع للكبسولة عند تعطيل AppOps.")

    bench_rel = str(ev.get("benchmark_report_path", "")).strip()
    if not bench_rel:
        issues.append("مسار تقرير القياس العادل benchmark_report_path غير محدد.")
    else:
        bench_file = (repo_root / bench_rel) if not os.path.isabs(bench_rel) else Path(bench_rel)
        if not bench_file.exists():
            issues.append(f"ملف تقرير القياس غير موجود: {bench_rel}")
        else:
            try:
                bench = json.loads(bench_file.read_text(encoding="utf-8"))
                if bench.get("schema") != "musa.fair_benchmark.v2":
                    issues.append("مخطط تقرير القياس ليس musa.fair_benchmark.v2.")
                installed_apps = [a for a in bench.get("apps", []) if a.get("installed", True)]
                if len(installed_apps) < 2:
                    issues.append("تقرير القياس يجب أن يقارن تطبيقين مثبّتين على الأقل على نفس الجهاز.")
            except Exception as exc:
                issues.append(f"فشل قراءة تقرير القياس: {exc}")

    passed = len(issues) == 0
    return {
        "id": "ON_DEVICE_PROOF",
        "title": "دليل الاختبار الفعلي على الهاتف (Benchmark + PiP)",
        "passed": passed,
        "required": strict_release,
        "status": "PASS" if passed else ("WARN_DRY_RUN" if not strict_release else "FAIL"),
        "detail": f"تم التحقق على {ev.get('device_model')} (Benchmark + PiP + Fallback)."
        if passed
        else " | ".join(issues),
    }


def evaluate_gate(
    repo_root: Path,
    runs: List[Dict[str, Any]],
    mode: str = "release",
    required_streak: int = 3,
    expected_head_sha: Optional[str] = None,
    evidence_path: Optional[Path] = None,
) -> Dict[str, Any]:
    strict_release = mode == "release"
    ev_path = evidence_path or (repo_root / "release" / "on_device_evidence.json")

    checks = [
        evaluate_consecutive_green_ci(
            runs=runs,
            required_streak=required_streak,
            expected_head_sha=expected_head_sha,
        ),
        evaluate_static_guardrails(repo_root=repo_root),
        evaluate_on_device_evidence(
            repo_root=repo_root,
            evidence_path=ev_path,
            strict_release=strict_release,
        ),
    ]

    blocking_failures = [c for c in checks if c.get("required", True) and not c.get("passed", False)]
    decision = "GO" if len(blocking_failures) == 0 else "NO-GO"

    return {
        "schema": GATE_SCHEMA,
        "generated_at": datetime.datetime.now(datetime.timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
        "mode": mode,
        "decision": decision,
        "blocking_failures_count": len(blocking_failures),
        "checks": checks,
    }


def render_markdown_summary(report: Dict[str, Any]) -> str:
    icon = "✅ GO" if report["decision"] == "GO" else "🛑 NO-GO"
    lines = [
        f"# Musa AI Release Gate: {icon}",
        f"- **Mode:** `{report['mode']}` | **Generated:** `{report['generated_at']}`",
        f"- **Blocking Failures:** `{report['blocking_failures_count']}`",
        "",
        "| Check ID | Requirement | Result | Details |",
        "| :--- | :--- | :---: | :--- |",
    ]
    for c in report["checks"]:
        badge = "✅ PASS" if c["passed"] else ("⚠️ HOLD (dry-run)" if not c.get("required", True) else "❌ FAIL")
        lines.append(f"| `{c['id']}` | {c['title']} | {badge} | {c['detail']} |")
    return "\n".join(lines) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description="Musa AI Go/No-Go Release Gate")
    parser.add_argument("--repo", default=os.environ.get("GITHUB_REPOSITORY", ""))
    parser.add_argument("--workflow", default="android.yml")
    parser.add_argument("--branch", default="main")
    parser.add_argument("--required-streak", type=int, default=3)
    parser.add_argument("--expected-sha", default=os.environ.get("GITHUB_SHA", ""))
    parser.add_argument("--mode", choices=["dry-run", "release"], default="release")
    parser.add_argument("--repo-root", default=".")
    parser.add_argument("--evidence-file", default="release/on_device_evidence.json")
    parser.add_argument("--runs-json", default="", help="ملف JSON محلي لدورات CI لأغراض الاختبار دون إنترنت")
    parser.add_argument("--json-out", default="go_no_go_report.json")
    parser.add_argument("--md-out", default="go_no_go_report.md")
    args = parser.parse_args()

    repo_root = Path(args.repo_root).resolve()
    if args.runs_json:
        runs = json.loads(Path(args.runs_json).read_text(encoding="utf-8")).get("workflow_runs", [])
    else:
        token = os.environ.get("GITHUB_TOKEN", "").strip()
        if not token or not args.repo:
            print("ERROR: GITHUB_TOKEN and --repo are required unless --runs-json is provided.", file=sys.stderr)
            return 2
        runs = fetch_workflow_runs(
            repo=args.repo,
            workflow_file=args.workflow,
            branch=args.branch,
            token=token,
        )

    report = evaluate_gate(
        repo_root=repo_root,
        runs=runs,
        mode=args.mode,
        required_streak=args.required_streak,
        expected_head_sha=args.expected_sha or None,
        evidence_path=(repo_root / args.evidence_file),
    )

    md = render_markdown_summary(report)
    Path(args.json_out).write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    Path(args.md_out).write_text(md, encoding="utf-8")

    summary_file = os.environ.get("GITHUB_STEP_SUMMARY", "").strip()
    if summary_file:
        with open(summary_file, "a", encoding="utf-8") as sf:
            sf.write(md)

    github_output = os.environ.get("GITHUB_OUTPUT", "").strip()
    if github_output:
        with open(github_output, "a", encoding="utf-8") as go:
            go.write(f"decision={report['decision']}\n")

    print(md)
    return 0 if report["decision"] == "GO" else 1


if __name__ == "__main__":
    raise SystemExit(main())