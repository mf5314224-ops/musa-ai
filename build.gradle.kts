// Top-level build file for the Musa AI on-device assistant app.
// LiteRT-LM (Google's on-device LLM runtime) + Qwen3/Gemma .litertlm models.
// Versions: AGP 8.2.2, Kotlin 2.0.21 (litertlm-android carries Kotlin 2.4
// metadata), Compose BOM 2024.09.00, compileSdk 34, JDK 17.
// Phase 2.0 adds Room (durable agent ledger) via KSP 2.0.21-1.0.25.
plugins {
    id("com.android.application") version "8.2.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.21" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.21" apply false
    id("com.google.devtools.ksp") version "2.0.21-1.0.25" apply false
    id("app.cash.paparazzi") version "1.3.5" apply false
}
