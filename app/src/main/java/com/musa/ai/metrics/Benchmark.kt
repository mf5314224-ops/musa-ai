package com.musa.ai.metrics

/**
 * Phase 3.0 — local benchmark harness + in-app grounding check.
 *
 * The benchmark tasks run through the EXISTING agent loop (Planner →
 * Operator → Reflector, via ChatViewModel.runAgentTask), on this app's
 * own screens, on this device. Nothing here invents a score: a task
 * passes only when the agent loop reports it completed.
 *
 * The grounding check is a ScreenSpot-STYLE check, not the real
 * ScreenSpot dataset: it resolves a few Arabic prompts against the
 * app's own static element list (the elements of the chat screen).
 * The dashboard labels it as an in-app check, explicitly.
 */

/** One benchmark task: an Arabic goal the Planner already understands. */
data class BenchmarkTask(
    val id: String,
    val name: String,
    val prompt: String
)

object BenchmarkTasks {
    val TASKS: List<BenchmarkTask> = listOf(
        BenchmarkTask("calc-1", "حساب: 12 + 8", "احسب 12 + 8"),
        BenchmarkTask("pct-1", "نسبة: 20% من 500", "كم 20% من 500"),
        BenchmarkTask("time-1", "الوقت الحالي", "الساعة كم دلوقتي؟"),
        BenchmarkTask("calc-2", "حساب: 45 × 6", "احسب 45 * 6"),
        BenchmarkTask("pct-2", "نسبة: 10% من 1200", "كم 10% من 1200"),
        BenchmarkTask("nav-1", "الانتقال إلى الإعدادات", "افتح الإعدادات"),
        BenchmarkTask("nav-2", "العودة إلى المحادثة", "ارجع للمحادثة")
    )
}

/** Outcome of one benchmark task, recorded by the ViewModel. */
data class BenchmarkResult(
    val taskId: String,
    val name: String,
    val passed: Boolean,
    /** Agent loop wall time; -1 when the run never finished (timeout). */
    val durationMs: Long,
    val summary: String
)

data class BenchmarkScore(val passed: Int, val total: Int) {
    /** Pass rate in 0..1. */
    val passRate: Double get() = successRate(passed, total)
}

/** Pure scoring: count passed results over all results. */
fun scoreBenchmark(results: List<BenchmarkResult>): BenchmarkScore =
    BenchmarkScore(passed = results.count { it.passed }, total = results.size)

// ---- ScreenSpot-style in-app grounding check ----

/** One known element of the app's own chat screen. */
data class GroundingElement(
    val id: String,
    val label: String,
    val description: String
)

/** One grounding prompt and the element it must resolve to. */
data class GroundingCheck(
    val prompt: String,
    val expectedElementId: String
)

data class GroundingScore(val hits: Int, val total: Int) {
    val hitRate: Double get() = successRate(hits, total)
}

object GroundingChecks {

    /** Static description of the chat screen's tappable elements. */
    val ELEMENTS: List<GroundingElement> = listOf(
        GroundingElement(
            "settings-btn", "زر الإعدادات",
            "أيقونة الترس في الشريط العلوي لشاشة المحادثة"
        ),
        GroundingElement(
            "send-btn", "زر الإرسال",
            "زر الإرسال الدائري بجانب حقل الكتابة أسفل الشاشة"
        ),
        GroundingElement(
            "input-field", "حقل الكتابة",
            "حقل إدخال الرسالة أسفل شاشة المحادثة"
        ),
        GroundingElement(
            "memory-btn", "زر الذاكرة",
            "زر «الذاكرة» في الشريط العلوي"
        ),
        GroundingElement(
            "new-chat-btn", "زر محادثة جديدة",
            "زر «+» في الشريط العلوي"
        ),
        GroundingElement(
            "mic-btn", "زر الميكروفون",
            "زر الميكروفون في الشريط العلوي لفتح المحادثة الصوتية"
        )
    )

    val CHECKS: List<GroundingCheck> = listOf(
        GroundingCheck("زر الإعدادات", "settings-btn"),
        GroundingCheck("زر الإرسال", "send-btn"),
        GroundingCheck("حقل الكتابة", "input-field"),
        GroundingCheck("زر الذاكرة", "memory-btn"),
        GroundingCheck("زر الميكروفون", "mic-btn")
    )

    /**
     * Resolve a prompt to an element: exact label first, then a
     * substring match either way. Returns null when nothing matches.
     */
    fun resolve(
        prompt: String,
        elements: List<GroundingElement> = ELEMENTS
    ): GroundingElement? {
        val clean = prompt.trim()
        if (clean.isEmpty()) return null
        return elements.firstOrNull { it.label == clean }
            ?: elements.firstOrNull { clean in it.label || it.label in clean }
    }

    /** Pure scoring over the checks: a hit is resolving to the expected element. */
    fun score(checks: List<GroundingCheck> = CHECKS): GroundingScore {
        val hits = checks.count { check ->
            resolve(check.prompt)?.id == check.expectedElementId
        }
        return GroundingScore(hits = hits, total = checks.size)
    }
}
