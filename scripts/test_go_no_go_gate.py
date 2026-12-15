import json
from pathlib import Path

from scripts.go_no_go_gate import (
    evaluate_consecutive_green_ci,
    evaluate_gate,
    evaluate_static_guardrails,
    render_markdown_summary,
)


def _make_clean_repo(tmp_path: Path) -> Path:
    (tmp_path / "app" / "src" / "main" / "java" / "com" / "musa" / "ai").mkdir(parents=True)
    (tmp_path / "scripts").mkdir(parents=True)
    (tmp_path / "release").mkdir(parents=True)
    (tmp_path / "benchmark_results").mkdir(parents=True)

    (tmp_path / "app" / "build.gradle.kts").write_text(
        'dependencies { implementation("dev.rikka.shizuku:api:13.0.0") }\n',
        encoding="utf-8",
    )
    (tmp_path / "app" / "src" / "main" / "java" / "com" / "musa" / "ai" / "Clean.kt").write_text(
        "package com.musa.ai\nclass Clean { fun ok() = true }\n",
        encoding="utf-8",
    )
    (tmp_path / "scripts" / "run_fair_benchmark.sh").write_text("#!/usr/bin/env bash\nexit 0\n", encoding="utf-8")
    return tmp_path


def _write_valid_device_evidence(repo: Path) -> None:
    bench_file = repo / "benchmark_results" / "fair_benchmark_test.json"
    bench_file.write_text(
        json.dumps(
            {
                "schema": "musa.fair_benchmark.v2",
                "apps": [
                    {"package": "com.musa.ai", "installed": True},
                    {"package": "com.other.app", "installed": True},
                ],
            }
        ),
        encoding="utf-8",
    )
    (repo / "release" / "on_device_evidence.json").write_text(
        json.dumps(
            {
                "schema": "musa.on_device_evidence.v1",
                "device_model": "Honor 600 Pro",
                "benchmark_report_path": "benchmark_results/fair_benchmark_test.json",
                "pip_real_mode_verified": True,
                "pip_remote_action_verified": True,
                "pip_appops_fallback_verified": True,
            }
        ),
        encoding="utf-8",
    )


def _run(num: int, conclusion: str, sha: str, event: str = "push") -> dict:
    return {
        "run_number": num,
        "status": "completed",
        "conclusion": conclusion,
        "head_sha": sha,
        "event": event,
        "created_at": f"2026-12-15T00:0{num % 10}:00Z",
    }


def test_three_consecutive_green_runs_pass_with_matching_sha():
    sha = "abcdef1234567890"
    runs = [
        _run(395, "success", sha),
        _run(394, "success", "1111111111111111"),
        _run(393, "success", "2222222222222222"),
        _run(392, "failure", "3333333333333333"),
    ]
    res = evaluate_consecutive_green_ci(runs, required_streak=3, expected_head_sha=sha)
    assert res["passed"] is True
    assert "#395" in res["detail"]


def test_broken_streak_fails_gate():
    sha = "abcdef1234567890"
    runs = [
        _run(395, "success", sha),
        _run(394, "failure", "1111111111111111"),
        _run(393, "success", "2222222222222222"),
        _run(392, "success", "3333333333333333"),
    ]
    res = evaluate_consecutive_green_ci(runs, required_streak=3, expected_head_sha=sha)
    assert res["passed"] is False
    assert "انكسر التسلسل الأخضر" in res["detail"]


def test_stale_head_sha_rejected_even_with_three_green_runs():
    runs = [
        _run(395, "success", "old_sha_11111111"),
        _run(394, "success", "old_sha_22222222"),
        _run(393, "success", "old_sha_33333333"),
    ]
    res = evaluate_consecutive_green_ci(runs, required_streak=3, expected_head_sha="new_untested_sha")
    assert res["passed"] is False
    assert "لا تطابق" in res["detail"]


def test_static_guardrails_block_forbidden_deps_shizuku_drift_and_secrets(tmp_path: Path):
    repo = _make_clean_repo(tmp_path)
    assert evaluate_static_guardrails(repo)["passed"] is True

    # كسر تثبيت Shizuku + إضافة Retrofit
    (repo / "app" / "build.gradle.kts").write_text(
        'dependencies { implementation("dev.rikka.shizuku:api:13.1.5"); implementation("com.squareup.retrofit2:retrofit:2.9.0") }\n',
        encoding="utf-8",
    )
    # تسريب سر + @JavascriptInterface
    (repo / "app" / "src" / "main" / "java" / "com" / "musa" / "ai" / "Bad.kt").write_text(
        '@JavascriptInterface fun leak() = "AIzaSyFakeLeakedKey12345678901234567890"\n',
        encoding="utf-8",
    )
    bad = evaluate_static_guardrails(repo)
    assert bad["passed"] is False
    assert len(bad["violations"]) >= 4


def test_full_gate_dry_run_vs_strict_release_mode(tmp_path: Path):
    repo = _make_clean_repo(tmp_path)
    sha = "deadbeef12345678"
    runs = [
        _run(395, "success", sha),
        _run(394, "success", "aaaa"),
        _run(393, "success", "bbbb"),
    ]

    # بدون ملف دليل الهاتف: ينجح dry-run بوضوح، لكن release يرفض بـ NO-GO
    dry = evaluate_gate(repo, runs, mode="dry-run", expected_head_sha=sha)
    assert dry["decision"] == "GO"

    strict_missing = evaluate_gate(repo, runs, mode="release", expected_head_sha=sha)
    assert strict_missing["decision"] == "NO-GO"
    assert strict_missing["blocking_failures_count"] == 1

    # بعد إرفاق دليل الهاتف الفعلي (Benchmark + PiP): يصبح القرار GO الكامل
    _write_valid_device_evidence(repo)
    strict_ready = evaluate_gate(repo, runs, mode="release", expected_head_sha=sha)
    assert strict_ready["decision"] == "GO"
    assert strict_ready["blocking_failures_count"] == 0

    md = render_markdown_summary(strict_ready)
    assert "✅ GO" in md
    assert "CI_3X_GREEN" in md