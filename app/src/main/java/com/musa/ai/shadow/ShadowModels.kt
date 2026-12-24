package com.musa.ai.shadow

/**
 * Stage 2 — Sico-GUI 2B shadow trial (architecture only, honest limits).
 *
 * WHY THIS IS NOT REAL Sico-GUI VISION (evidence: the study file
 * `دراسة-Sico-GUI-لتطبيق-موسى.md`, 2026-12-22):
 *  - Official Sico-GUI weights are BF16 Hugging Face files meant for a
 *    GPU computer + Python/vLLM driving the phone from outside.
 *  - Musa AI runs Kotlin/Compose + LiteRT-LM 0.19.1 with `.litertlm`
 *    files. There is no official Sico-GUI `.litertlm`.
 *  - Community GGUF builds need llama.cpp + a separate `mmproj` vision
 *    file; this app has no llama.cpp.
 *  - The one community LiteRT build is Sico-GUI-**4B** INT8 (5.7GB,
 *    4096 context), tested by its author on Linux/Mac with LiteRT-LM
 *    0.20.1 — never on an Android phone, and not our 0.19.1.
 * So a real Sico-GUI 2B cannot run inside LiteRT-LM as-is today.
 *
 * What this package implements instead is the full shadow-mode
 * architecture around the closest local path that already exists:
 * an existing local catalog model (Qwen3 1.7B, see
 * [LocalCatalogShadowClient]) reading the accessibility-tree TEXT of
 * the current screen — clearly labelled NOT Sico-GUI and NOT vision.
 * When a verified Sico-GUI 2B `.litertlm` exists, only the
 * [ShadowModelClient] implementation changes; the safety gate, the
 * one-step rule and the approval flow stay exactly as they are.
 *
 * Hard rules baked into the types themselves:
 *  - A suggestion carries NO coordinates. Coordinate tapping is
 *    impossible by construction; clicks name a real on-screen element.
 *  - A [ScreenSnapshot] carries NO screenshot bytes. There is nothing
 *    here that could be uploaded to a server; the model input is
 *    on-phone text only, and the model itself is on-phone.
 *  - There is no send/delete/pay action type at all. The parser and
 *    the gate additionally reject those words if a model invents them.
 */

/** The only actions a shadow suggestion may ever propose. */
enum class ShadowActionType(val wireName: String, val labelAr: String) {
    CLICK_ELEMENT("click_element", "الدوس على عنصر ظاهر"),
    TYPE_TEXT("type_text", "كتابة نص في خانة ظاهرة"),
    SCROLL_FORWARD("scroll_forward", "التمرير لأسفل"),
    SCROLL_BACKWARD("scroll_backward", "التمرير لأعلى"),
    GO_BACK("go_back", "الرجوع خطوة"),
    GO_HOME("go_home", "الذهاب للشاشة الرئيسية"),
    OPEN_APP("open_app", "فتح تطبيق"),
    WAIT("wait", "الانتظار"),
    DONE("done", "المهمة خلصت"),
    ASK_USER("ask_user", "سؤال محمود");

    /** True when approving this step would move the phone screen. */
    val touchesDevice: Boolean
        get() = this != WAIT && this != DONE && this != ASK_USER

    companion object {
        fun fromWireName(name: String): ShadowActionType? =
            entries.firstOrNull { it.wireName == name.trim().lowercase() }
    }
}

/**
 * One visible element of the current screen, as TEXT only.
 * [label] is already sanitised: a password field's real text is never
 * read into this type (see [ShadowSnapshotSanitizer]).
 */
data class ShadowScreenElement(
    val label: String,
    val viewId: String? = null,
    val className: String? = null,
    val clickable: Boolean = false,
    val editable: Boolean = false,
    val password: Boolean = false,
    val scrollable: Boolean = false
)

/**
 * Text-only snapshot of the current screen. Deliberately has no
 * bitmap/screenshot field: screenshots stay on the phone because this
 * pipeline never takes one.
 */
data class ShadowScreenSnapshot(
    val foregroundPackage: String,
    val elements: List<ShadowScreenElement>,
    val capturedAtMs: Long
) {
    fun findByLabel(label: String): ShadowScreenElement? {
        val wanted = label.trim()
        return elements.firstOrNull { it.label.trim().equals(wanted, ignoreCase = true) }
            ?: elements.firstOrNull { it.label.trim().contains(wanted, ignoreCase = true) }
    }
}

/**
 * Exactly ONE proposed step. The controller holds at most one pending
 * suggestion at a time, and nothing executes until Mahmoud approves
 * this specific suggestion (see [ShadowTrialController]).
 */
data class ShadowStepSuggestion(
    val id: String,
    val task: String,
    val stepIndex: Int,
    val actionType: ShadowActionType,
    val targetLabel: String? = null,
    val targetPackage: String? = null,
    val textToType: String? = null,
    val reasonAr: String,
    /** Honest model identity shown to Mahmoud, e.g. NOT Sico-GUI. */
    val modelLabelAr: String,
    val createdAtMs: Long
) {
    /** Short Arabic summary Mahmoud reads before approving. */
    fun summaryAr(): String = buildString {
        append(actionType.labelAr)
        targetLabel?.takeIf { it.isNotBlank() }?.let { append(": «").append(it).append("»") }
        targetPackage?.takeIf { it.isNotBlank() }?.let { append(" (").append(it).append(")") }
        textToType?.takeIf { it.isNotBlank() }?.let { append(" — النص: «").append(it).append("»") }
    }
}

enum class ShadowBlockCategory {
    DANGEROUS_ACTION,
    SENSITIVE_PACKAGE,
    PASSWORD_OR_OTP,
    TARGET_NOT_ON_SCREEN,
    STEP_LIMIT,
    SESSION_NOT_ACTIVE,
    MALFORMED_SUGGESTION
}

sealed class ShadowVerdict {
    data class Allowed(val suggestion: ShadowStepSuggestion) : ShadowVerdict()
    data class Blocked(
        val category: ShadowBlockCategory,
        val reasonAr: String,
        val suggestion: ShadowStepSuggestion? = null
    ) : ShadowVerdict()
}

enum class ShadowStepDecision { APPROVED, REJECTED, BLOCKED, EXECUTION_DENIED, EXECUTION_FAILED }

/** One line of trial history so Mahmoud can judge صح/غلط per step. */
data class ShadowStepRecord(
    val stepIndex: Int,
    val summaryAr: String,
    val reasonAr: String,
    val decision: ShadowStepDecision,
    val resultAr: String,
    val atMs: Long
)

object ShadowTrialLimits {
    /** Small hard cap from the study's safe-trial plan. */
    const val MAX_STEPS: Int = 10

    /** Cap on total suggestions (incl. rejected/blocked) per trial. */
    const val MAX_SUGGESTIONS: Int = 30
    const val MAX_ELEMENTS_IN_SNAPSHOT: Int = 80
    const val MAX_LABEL_CHARS: Int = 80
    const val MAX_TYPED_TEXT_CHARS: Int = 60
    const val MAX_TASK_CHARS: Int = 300
}
