package com.musa.ai

/**
 * Catalog of on-device models the app can download and run with LiteRT-LM.
 * All files are .litertlm bundles from the litert-community organization on
 * Hugging Face. URLs were verified to resolve (HTTP 302 to the file CDN).
 *
 * Qwen models are Apache-2.0 and NOT gated: they download with no account
 * and no token. Gemma 4 E2B is gated by Google's Gemma license: the user must
 * accept the license on Hugging Face and paste a (free) HF access token in
 * Settings before it can be downloaded.
 */
data class ModelInfo(
    val id: String,
    val displayName: String,
    val fileName: String,
    val url: String,
    val sizeBytes: Long,
    val sizeLabel: String,
    val speedNote: String,
    val description: String,
    val requiresToken: Boolean,
    val thinkingCapable: Boolean
)

object ModelCatalog {

    val QWEN_06B = ModelInfo(
        id = "qwen3-0.6b-nothink",
        displayName = "Qwen3 0.6B — سريع",
        fileName = "qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm",
        url = "https://huggingface.co/litert-community/Qwen3-0.6B-int4/resolve/main/qwen3_0.6b_nothink_q4_block32_ekv1280.litertlm",
        sizeBytes = 328L * 1024 * 1024,
        sizeLabel = "328 ميجا",
        speedNote = "الأسرع — حتى 80 رمز/ثانية على Snapdragon 8 Elite",
        description = "أصغر نموذج وأسرعه. إجابات مباشرة وقصيرة بدون تفكير مطوّل. مناسب للأسئلة السريعة والتلخيص.",
        requiresToken = false,
        thinkingCapable = false
    )

    val QWEN_17B = ModelInfo(
        id = "qwen3-1.7b",
        displayName = "Qwen3 1.7B — متوازن",
        fileName = "Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
        url = "https://huggingface.co/litert-community/Qwen3-1.7B/resolve/main/Qwen3-1.7B_dynamic_wi4b32_afp32.litertlm",
        sizeBytes = 932L * 1024 * 1024,
        sizeLabel = "932 ميجا",
        speedNote = "حتى 39 رمز/ثانية — إجابات أدق مع تفكير اختياري",
        description = "توازن جيد بين السرعة والجودة. يمكنه التفكير قبل الإجابة على الأسئلة الأصعب.",
        requiresToken = false,
        thinkingCapable = true
    )

    val GEMMA4_E2B = ModelInfo(
        id = "gemma4-e2b",
        displayName = "Gemma 4 E2B — الأقوى",
        fileName = "gemma-4-E2B-it.litertlm",
        url = "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm",
        sizeBytes = 2583L * 1024 * 1024,
        sizeLabel = "2.6 جيجا",
        speedNote = "47–52 رمز/ثانية — سياق 128 ألف رمز",
        description = "أقوى نموذج صغير من جوجل. الأفضل للمهام الصعبة على الجهاز. يحتاج قبول رخصة Gemma على Hugging Face وتوكن مجاني.",
        requiresToken = true,
        thinkingCapable = false
    )

    val ALL: List<ModelInfo> = listOf(QWEN_06B, QWEN_17B, GEMMA4_E2B)

    /**
     * C-038 (C-033 follow-up) — the seven PLACEHOLDER entries from
     * council models.json (status PLACEHOLDER, selectable=false):
     * ChatGPT, Qwen API, Kimi, Claude, GLM, Copilot, DeepSeek.
     * VERIFIED against the app code: NONE of these ids exists in
     * ModelCatalog.ALL (only the three on-device models above do),
     * so the ModelPickerSheet never listed them — the task's
     * background ("7 PLACEHOLDER items appear in the picker") is
     * not what the code does. This set exists so the exclusion is
     * EXPLICIT and unit-tested instead of accidental: the picker
     * filters through [isOfferableInPicker], and any future
     * registry that adds one of these ids stays excluded by
     * default. No prices, no capabilities, no claims about these
     * providers are recorded here — only their ids, copied
     * verbatim from council/round1/models.json.
     */
    val PLACEHOLDER_IDS: Set<String> = setOf(
        "chatgpt-openai",
        "qwen-api-alibaba",
        "kimi-moonshot",
        "claude-anthropic",
        "glm-zhipu",
        "copilot-microsoft",
        "deepseek"
    )

    /**
     * C-038 — true when a model id may be offered as a choice in
     * the picker. A PLACEHOLDER id is never offerable, even if
     * some future list contains it; every id in [ALL] is
     * offerable (downloadability is a separate, existing check
     * in the picker — a model must also be downloaded).
     */
    fun isOfferableInPicker(id: String): Boolean = id !in PLACEHOLDER_IDS

    val DEFAULT: ModelInfo = QWEN_06B

    fun byId(id: String): ModelInfo = ALL.firstOrNull { it.id == id } ?: DEFAULT
}
