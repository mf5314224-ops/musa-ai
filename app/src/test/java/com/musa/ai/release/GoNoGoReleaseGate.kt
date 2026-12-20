package com.musa.ai.release

import com.musa.ai.benchmark.ComparisonVerdict

// Gemini Batch4: Go/No-Go gate. Pure JVM. No fabricated evidence:
// every input is an explicit fact supplied by CI/device proof; a
// missing or lost item is No-Go, never assumed green.

data class ReleaseEvidence(
    val consecutiveGreenCi: Int,
    val unitTestsPassed: Int,
    val unitTestsFailed: Int,
    val emulatorSmokePassed: Boolean,
    val pipProvenOnDevice: Boolean,
    val benchmarkOverall: ComparisonVerdict,
    val benchmarkMeasuredOnDevice: Boolean,
    val signingVerified: Boolean,
)

data class GoNoGoResult(
    val go: Boolean,
    val blockersAr: List<String>,
) {
    val labelAr: String get() = if (go) "GO — جاهز للإصدار" else "NO-GO — غير جاهز"
}

object GoNoGoReleaseGate {

    const val REQUIRED_GREEN_CI = 3

    fun evaluate(evidence: ReleaseEvidence): GoNoGoResult {
        val blockers = mutableListOf<String>()
        if (evidence.consecutiveGreenCi < REQUIRED_GREEN_CI) {
            blockers += "يلزم $REQUIRED_GREEN_CI CI خضراء متتالية " +
                "(الحالي ${evidence.consecutiveGreenCi})"
        }
        if (evidence.unitTestsFailed > 0 || evidence.unitTestsPassed <= 0) {
            blockers += "اختبارات الوحدة غير نظيفة " +
                "(ناجح ${evidence.unitTestsPassed}، فاشل ${evidence.unitTestsFailed})"
        }
        if (!evidence.emulatorSmokePassed) {
            blockers += "اختبار المحاكي غير مثبت"
        }
        if (!evidence.pipProvenOnDevice) {
            blockers += "PiP غير مثبت على جهاز حقيقي"
        }
        if (!evidence.benchmarkMeasuredOnDevice) {
            blockers += "قياس السرعة غير مقاس على الجهاز"
        }
        when (evidence.benchmarkOverall) {
            ComparisonVerdict.LOSE ->
                blockers += "موسى خسر مقارنة سرعة — No-Go حتى الإصلاح"
            ComparisonVerdict.INCONCLUSIVE ->
                blockers += "مقارنة السرعة غير حاسمة — لا ادعاء تفوق"
            ComparisonVerdict.WIN -> Unit
        }
        if (!evidence.signingVerified) {
            blockers += "توقيع الإصدار غير متحقق"
        }
        return GoNoGoResult(go = blockers.isEmpty(), blockersAr = blockers)
    }
}
