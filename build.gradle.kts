// Top-level build file for the Musa AI on-device assistant app.
// LiteRT-LM (Google's on-device LLM runtime) + Qwen3/Gemma .litertlm models.
// Versions: AGP 8.11.1, Kotlin 2.4.0 (litertlm-android 0.19.1 carries Kotlin
// 2.4 metadata, so the compiler MUST be 2.4.0 — a 2.0.x compiler cannot read
// it, and version constraints cannot downgrade a library's own metadata),
// Compose BOM 2024.09.00, compileSdk 34, JDK 17, Gradle 8.13.
// Phase 2.0 adds Room (durable agent ledger) via KSP 2.3.10. NOTE: since
// KSP 2.3.0 the version is NOT tied to Kotlin anymore — there is no
// "2.4.0-1.0.24"; KSP 2.3.10+ is the release that works with Kotlin 2.4.
plugins {
    id("com.android.application") version "8.11.1" apply false
    id("org.jetbrains.kotlin.android") version "2.4.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.0" apply false
    id("com.google.devtools.ksp") version "2.3.10" apply false
    id("app.cash.paparazzi") version "1.3.5" apply false
    id("io.github.takahirom.roborazzi") version "1.81.0" apply false
}
