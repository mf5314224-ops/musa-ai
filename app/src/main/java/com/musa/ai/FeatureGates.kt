package com.musa.ai

/**
 * Gemini gates 0-4 (2026-12-13): single registry for the 100+ feature
 * surface. Rule: a feature is only [FeatureGateState.READY] with a real
 * engine behind it; anything else stays hidden/disabled, never a dead
 * button. [evidence] names the proof (CI/test/device), never a claim.
 */
enum class FeatureGateState { READY, NEEDS_SETUP, UNAVAILABLE }

data class FeatureGate(
    val id: String,
    val titleAr: String,
    val gate: Int,
    val state: FeatureGateState,
    val evidence: String,
)

val FEATURE_GATES: List<FeatureGate> = listOf(
    FeatureGate("chat_local", "محادثة محلية", 0, FeatureGateState.NEEDS_SETUP, "needs downloaded model; CI build+unit tests"),
    FeatureGate("chat_cloud", "محادثة سحابية مجانية", 0, FeatureGateState.NEEDS_SETUP, "needs provider key in Settings; free registry only"),
    FeatureGate("model_manager", "مدير النماذج", 0, FeatureGateState.READY, "catalog tests; emulator download gate"),
    FeatureGate("linux_terminal", "لينكس داخل التطبيق", 1, FeatureGateState.NEEDS_SETUP, "pinned proot+rootfs, SHA gate; device proof pending"),
    FeatureGate("licenses", "التراخيص داخل التطبيق", 1, FeatureGateState.READY, "assets/licenses 5 files verified in tree be33f96"),
    FeatureGate("phone_control", "التحكم في الهاتف", 2, FeatureGateState.NEEDS_SETUP, "accessibility opt-in; STOP; no passwords"),
    FeatureGate("ocr_tap", "OCR والضغط", 2, FeatureGateState.READY, "70% confidence gate + tests; device proof pending"),
    FeatureGate("agents", "الوكلاء والمجلس", 2, FeatureGateState.NEEDS_SETUP, "presence file; tier gate; per-task stop"),
    FeatureGate("debate", "المناظرة", 2, FeatureGateState.NEEDS_SETUP, "budget cap; owner stop only"),
    FeatureGate("voice", "الصوت", 3, FeatureGateState.NEEDS_SETUP, "mic permission + Gemini key"),
    FeatureGate("memory", "الذاكرة", 3, FeatureGateState.READY, "Room store + tests"),
    FeatureGate("live_window", "النافذة الحية", 3, FeatureGateState.NEEDS_SETUP, "PiP/minimise; true stream needs Shizuku pairing"),
    FeatureGate("proof_dashboard", "لوحة الإثبات والسرعة", 4, FeatureGateState.READY, "first-token p50/p90 + warm-up metrics"),
    FeatureGate("plugins", "الإضافات", 4, FeatureGateState.READY, "availability honest; unavailable cannot enable"),
    FeatureGate("in_app_browser", "متصفح داخل التطبيق", 4, FeatureGateState.UNAVAILABLE, "not built; switch disabled"),
)

fun visibleFeatureGates(): List<FeatureGate> =
    FEATURE_GATES.filter { it.state != FeatureGateState.UNAVAILABLE }
