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

    val DEFAULT: ModelInfo = QWEN_06B

    fun byId(id: String): ModelInfo = ALL.firstOrNull { it.id == id } ?: DEFAULT
}
