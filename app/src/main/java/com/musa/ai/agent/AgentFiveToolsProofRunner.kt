package com.musa.ai.agent

import android.os.SystemClock
import kotlinx.coroutines.CancellationException

// Gemini Batch3 block 74, adapted to the real repo (2026-12-15):
// - No ToolRegistry / ToolCallRequest / ToolResult exists in the real code
//   (grep of /tmp/batch3-bases + ci-upload), and MusaTools.kt (root package)
//   is the LiteRT-LM ToolSet (calculate/percentage/now), NOT a UI-tool
//   registry — so the request/result/port types are self-contained here.
//   The caller wires [ToolExecutorPort] to the real accessibility executor
//   for the five UI tools; this runner only judges the evidence.
// - com.musa.ai.core.util.ResponseContract does not exist, so
//   [FiveToolsProofMatrixReport.toContractMarkdown] formats the contract
//   markdown itself, in the exact shape ResponseContractParser
//   (ui/components/StructuredResponseContractCard.kt) parses.
// - A throwing executor becomes a FAIL step (never a fake pass, never a
//   crashed suite); CancellationException is always rethrown.

/** One UI-tool invocation requested by the proof runner. */
data class ToolCallRequest(
    val toolName: String,
    val args: Map<String, String> = emptyMap(),
    val conversationId: String = "e2e_proof"
)

/**
 * Outcome of one UI tool. [Success.beforeHash]/[Success.afterHash] are
 * screen-state fingerprints taken immediately before/after execution;
 * a state-changing tool only passes when they differ.
 */
sealed class ToolResult {
    data class Success(
        val verified: Boolean,
        val beforeHash: String,
        val afterHash: String,
        val evidence: String,
        val durationMs: Long = 0L
    ) : ToolResult()

    data class Failure(
        val code: String,
        val reasonAr: String,
        val durationMs: Long = 0L
    ) : ToolResult()
}

/** Port the app implements over its real accessibility/tool executor. */
fun interface ToolExecutorPort {
    suspend fun execute(request: ToolCallRequest): ToolResult
}

data class FiveToolStepProof(
    val toolName: String,
    val labelAr: String,
    val passed: Boolean,
    val verifiedStateChange: Boolean,
    val beforeHash: String,
    val afterHash: String,
    val evidence: String,
    val durationMs: Long
)

data class FiveToolsProofMatrixReport(
    val steps: List<FiveToolStepProof>,
    val passedCount: Int,
    val totalCount: Int,
    val totalDurationMs: Long
) {
    val allPassed: Boolean get() = passedCount == totalCount && totalCount == 5

    /** Contract markdown: الخلاصة / تم / لم يتم / الدليل / الخطوة التالية. */
    fun toContractMarkdown(): String {
        val summary = if (allPassed) {
            "نجح إثبات الأدوات الخمس الأساسية بالكامل ($passedCount/$totalCount) بدليل تغيّر حالة موضوعي."
        } else {
            "اكتمل فحص الأدوات الخمس بنتيجة ($passedCount/$totalCount) — يلزم معالجة الأدوات المتعثرة."
        }
        val evidenceText = steps.joinToString(" | ") { s ->
            "${s.toolName}:${if (s.passed) "OK" else "FAIL"}(${s.beforeHash.take(6)}->${s.afterHash.take(6)})"
        }
        return buildString {
            appendLine("**الخلاصة:** $summary")
            appendLine()
            steps.filter { it.passed }.forEach {
                appendLine("- تم: ${it.labelAr} (${it.toolName}) — ${it.durationMs}ms")
            }
            steps.filterNot { it.passed }.forEach {
                appendLine("- لم يتم: ${it.labelAr} (${it.toolName}): ${it.evidence}")
            }
            appendLine()
            appendLine("**الدليل:** $evidenceText")
            if (!allPassed) {
                appendLine()
                appendLine("**الخطوة التالية:** تأكد من تفعيل خدمة الوصول ثم أعد تشغيل فحص الأدوات الخمس.")
            }
        }.trim()
    }
}

/**
 * منفّذ مصفوفة إثبات الأدوات الخمس E2E:
 * 1) read_screen     (قراءة الشاشة الحالية)
 * 2) open_app        (فتح الإعدادات + إثبات تغيّر الشاشة beforeHash != afterHash)
 * 3) tap_element     (الضغط على عنصر + إثبات تغيّر الشاشة)
 * 4) input_text      (إدخال نص + إثبات تغيّر الحقل/الشاشة)
 * 5) navigate_system (رجوع النظام BACK + إثبات تغيّر الشاشة)
 *
 * Steps run sequentially on purpose: each step's screen state is the next
 * step's starting state, so parallelising would corrupt the hash evidence.
 */
class AgentFiveToolsProofRunner(
    private val executor: ToolExecutorPort
) {

    suspend fun runFullProofSuite(
        targetAppQuery: String = "الإعدادات",
        tapTargetText: String = "البحث",
        sampleInputText: String = "موسى",
        conversationId: String = "e2e_proof"
    ): FiveToolsProofMatrixReport {
        val suiteStart = SystemClock.elapsedRealtime()
        // toolName, labelAr, request, requiresHashChange
        val plan: List<PlanStep> = listOf(
            PlanStep(
                "read_screen", "قراءة الشاشة",
                ToolCallRequest("read_screen", emptyMap(), conversationId),
                requiresHashChange = false
            ),
            PlanStep(
                "open_app", "فتح التطبيق",
                ToolCallRequest("open_app", mapOf("query" to targetAppQuery), conversationId),
                requiresHashChange = true
            ),
            PlanStep(
                "tap_element", "النقر على عنصر",
                ToolCallRequest("tap_element", mapOf("text" to tapTargetText), conversationId),
                requiresHashChange = true
            ),
            PlanStep(
                "input_text", "إدخال نص",
                ToolCallRequest(
                    "input_text",
                    mapOf("target" to tapTargetText, "text" to sampleInputText),
                    conversationId
                ),
                requiresHashChange = true
            ),
            PlanStep(
                "navigate_system", "تنقل النظام (رجوع)",
                ToolCallRequest("navigate_system", mapOf("action" to "BACK"), conversationId),
                requiresHashChange = true
            )
        )

        val proofs = mutableListOf<FiveToolStepProof>()
        for (step in plan) {
            val stepStart = SystemClock.elapsedRealtime()
            val result: ToolResult = try {
                executor.execute(step.request)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                ToolResult.Failure(
                    code = "EXECUTOR_EXCEPTION",
                    reasonAr = "استثناء أثناء تنفيذ ${step.toolName}: ${e.message ?: e.javaClass.simpleName}"
                )
            }
            val elapsed = (SystemClock.elapsedRealtime() - stepStart).coerceAtLeast(0L)
            proofs.add(step.toProof(result, elapsed))
        }

        return FiveToolsProofMatrixReport(
            steps = proofs,
            passedCount = proofs.count { it.passed },
            totalCount = proofs.size,
            totalDurationMs = (SystemClock.elapsedRealtime() - suiteStart).coerceAtLeast(0L)
        )
    }

    private data class PlanStep(
        val toolName: String,
        val labelAr: String,
        val request: ToolCallRequest,
        val requiresHashChange: Boolean
    ) {
        fun toProof(result: ToolResult, elapsedMs: Long): FiveToolStepProof = when (result) {
            is ToolResult.Success -> {
                val stateChanged = result.beforeHash.isNotBlank() &&
                    result.afterHash.isNotBlank() &&
                    result.beforeHash != result.afterHash
                val objectivePass = result.verified && (!requiresHashChange || stateChanged)
                FiveToolStepProof(
                    toolName = toolName,
                    labelAr = labelAr,
                    passed = objectivePass,
                    verifiedStateChange = stateChanged,
                    beforeHash = result.beforeHash,
                    afterHash = result.afterHash,
                    evidence = if (objectivePass) {
                        result.evidence
                    } else {
                        "رفض النجاح المزيف: لم يثبت تغيّر بصمة الشاشة " +
                            "(${result.beforeHash} == ${result.afterHash}) أو غاب التحقق."
                    },
                    durationMs = if (result.durationMs > 0L) result.durationMs else elapsedMs
                )
            }
            is ToolResult.Failure -> FiveToolStepProof(
                toolName = toolName,
                labelAr = labelAr,
                passed = false,
                verifiedStateChange = false,
                beforeHash = "-",
                afterHash = "-",
                evidence = "${result.code}: ${result.reasonAr}",
                durationMs = if (result.durationMs > 0L) result.durationMs else elapsedMs
            )
        }
    }
}
