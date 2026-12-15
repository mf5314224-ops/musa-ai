import java.io.FileInputStream
import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp")
    id("io.github.takahirom.roborazzi")
}

// Gemini gap-closure f18 (idx31): RELEASE signing from env (CI release.yml)
// or local keystore.properties (gitignored; see keystore.properties.example).
// GRACEFUL FALLBACK: with neither present (normal debug CI), hasReleaseSigning
// is false, no "release" signing config is created, and the release build
// type falls back to the persistent debug signing below — debug CI stays
// green and version/debug identity are untouched. A real signed release is
// produced only by .github/workflows/release.yml, which fails before building
// if the keystore secret is missing, so it can never ship debug-signed.
val ksProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) FileInputStream(f).use { load(it) }
}
fun signProp(env: String, key: String): String? =
    System.getenv(env)?.takeIf { it.isNotBlank() }
        ?: ksProps.getProperty(key)?.takeIf { it.isNotBlank() }

val ksPath = signProp("MUSA_KEYSTORE_FILE", "storeFile")
val ksStorePass = signProp("MUSA_KEYSTORE_PASSWORD", "storePassword")
val ksAlias = signProp("MUSA_KEY_ALIAS", "keyAlias")
val ksKeyPass = signProp("MUSA_KEY_PASSWORD", "keyPassword")
val hasReleaseSigning = !ksPath.isNullOrBlank() && !ksStorePass.isNullOrBlank() &&
    !ksAlias.isNullOrBlank() && !ksKeyPass.isNullOrBlank() &&
    rootProject.file(ksPath!!).exists()

android {
    namespace = "com.musa.ai"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.musa.ai"
        minSdk = 26
        targetSdk = 34
        // Gemini hard batch 1: bump so the safe-mode build installs
        // OVER the 2.2.0/code-4 build on Mahmoud's phone (same
        // persistent debug signing below — do not change it, or
        // Android refuses the update and data/models are at risk).
        versionCode = 5
        versionName = "2.3.0"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    // Round 7 (2026-12-07): ONE permanent debug signing key for every
    // CI build. Before this, each GitHub runner generated its own
    // debug keystore, so every build had a different signature and
    // Android refused to install it over the previous build
    // ("App not installed" — INSTALL_FAILED_UPDATE_INCOMPATIBLE).
    // The keystore file lives in the repo (app/musa-debug.keystore);
    // this is a DEBUG key only, never a release key, and its password
    // is committed on purpose so CI can sign every build identically.
    // Consequence: build 134 still needs ONE uninstall of build 133
    // (signed with the old throwaway key); from build 134 on, updates
    // install normally over the previous build.
    signingConfigs {
        // CI #134: the Android plugin already creates a "debug"
        // signing config — create() threw "already exists", so
        // configure the existing one instead of creating it.
        getByName("debug") {
            storeFile = file("musa-debug.keystore")
            storePassword = "musa-debug-2026"
            keyAlias = "musa-debug"
            keyPassword = "musa-debug-2026"
            storeType = "PKCS12"
        }
        if (hasReleaseSigning) {
            create("release") {
                storeFile = rootProject.file(ksPath!!)
                storePassword = ksStorePass
                keyAlias = ksAlias
                keyPassword = ksKeyPass
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
                enableV4Signing = true
            }
        }
    }

    buildTypes {
        debug {
            signingConfig = signingConfigs.getByName("debug")
        }
        release {
            // Gemini f18: R8 minify + resource shrink, never debuggable.
            // Signing: real release key when provided, else persistent
            // debug fallback (see hasReleaseSigning above).
            isMinifyEnabled = true
            isShrinkResources = true
            isDebuggable = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = if (hasReleaseSigning) {
                signingConfigs.getByName("release")
            } else {
                signingConfigs.getByName("debug")
            }
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
        // Gemini f8/f25: AIDL for IMusaShizukuDiagService (part B).
        aidl = true
        // SignedWebMessageCodec (part B) reads BuildConfig.DEBUG; AGP 8+
        // does not generate BuildConfig unless this is enabled.
        buildConfig = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    packaging {
        // libproot.so must be EXTRACTED to nativeLibraryDir so it can
        // be executed (W^X blocks exec from filesDir; page-aligned
        // in-APK libs are not real files). Legacy packaging extracts.
        jniLibs {
            useLegacyPackaging = true
        }
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
    // C-046 (coordinator-applied): keep traineddata uncompressed in the
    // APK so TessDataProvisioner can use assets.openFd().length (< 1 ms)
    // instead of decompressing 5.55 MB on every check (~100 ms).
    androidResources {
        noCompress += "traineddata"
    }
}

// Kotlin 2.4 removed the old kotlinOptions DSL (jvmTarget = "17" is now an
// error) — the JVM target now lives in compilerOptions.
kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    // No version constraints on Kotlin libraries: litertlm-android 0.19.1
    // carries Kotlin 2.4 metadata, so the project compiler is Kotlin 2.4.0
    // and reads every library's metadata natively. (Constraints were tried
    // before — they cannot downgrade a library's own compiled metadata, so
    // the 2.0.21 compiler still failed on litertlm-android itself.)
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.5")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.5")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation(platform("androidx.compose:compose-bom:2024.09.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")
    // Google's on-device LLM runtime (LiteRT-LM). Model files (.litertlm) are
    // downloaded at runtime into the app's private storage, never bundled.
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.19.1")
    // Room — durable agent ledger (checkpoint + idempotency per step).
    // 2.8.5 (not 2.6.1): Room 2.6.1's KSP processor crashes on Kotlin 2.4 /
    // KSP 2.3 with "unexpected jvm signature V" while processing @Query
    // methods; 2.8.5 is the latest 2.x release and is built for KSP 2.3.
    implementation("androidx.room:room-runtime:2.8.5")
    implementation("androidx.room:room-ktx:2.8.5")
    ksp("androidx.room:room-compiler:2.8.5")
    // C-027 (Round 3) — WorkManager 2.10.5, pinned in
    // council/round2/VERSION_PINS.md §(a); unblocks C-002
    // (DebateForegroundService is a dataSync foreground service).
    // 2.12.0 is the upgrade candidate ONLY — not pinned.
    // CI #115: WorkManager 2.10.5 needs compileSdk 35+ (checkDebugAarMetadata
    // failed on 34) — compileSdk raised to 36; targetSdk stays 34.
    implementation("androidx.work:work-runtime-ktx:2.10.5")
    // Gemini gap-closure f8 (idx21): Shizuku 13.1.5 api+provider for the
    // AIDL UserService diagnostics (MusaShizukuDiagService, part B).
    // WARNING (CI #117): 13.1.5 made Shizuku.newProcess private; 13.0.0 was
    // pinned for ShizukuShell.kt. Parent must confirm no remaining caller
    // uses Shizuku.newProcess before upload, or revert these two lines to
    // 13.0.0 (the AIDL diag service itself does not need newProcess).
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")
    // Verdict 3(b): Migration tests run against a real DB.
    testImplementation("androidx.room:room-testing:2.8.5")
    // Phase 3.0 — OkHttp for the Gemini Live WebSocket (full-duplex voice).
    // 4.12.0 is the stable release; no other new dependency is allowed.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    // C-027 (Round 3) — Tesseract4Android 4.9.0 (Standard variant), the
    // OCR engine for C-019 (VERSION_PINS.md §c): ML Kit Text Recognition
    // v2 has no Arabic script model, so it cannot satisfy the mandatory
    // Arabic + English requirement. Published via JitPack — see
    // settings.gradle.kts. C-029 still has to delete the ML Kit path
    // from OcrEngine; this line only makes C-019 compilable.
    implementation("cz.adaptech.tesseract4android:tesseract4android:4.9.0")

    testImplementation("junit:junit:4.13.2")
    // Plain-JVM unit tests use org.json (approval/order JSON). The
    // android.jar stub throws RuntimeException("Stub!"); Paparazzi's
    // transitive deps used to mask this, so after its removal the
    // real org.json must be on the unit-test classpath explicitly.
    // Test-only: the APK keeps using Android's built-in org.json.
    testImplementation("org.json:json:20250517")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    // Roborazzi (2026-12-13): Paparazzi removed after 21 PNGs recorded
    // in CI 249; screenshot proof is Robolectric Native Graphics.
    testImplementation("io.github.takahirom.roborazzi:roborazzi:1.81.0")
    testImplementation("io.github.takahirom.roborazzi:roborazzi-compose:1.81.0")
    // C-041 — instrumented-test deps for SecondVirtualDisplayExperimentTest
    // (the second-createVirtualDisplay dispute settler). Added as
    // declarations only: no local build was run in this round, so
    // compilation is verified by CI (C-032), not here.
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test:core:1.6.1")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Verdict 3(c): Room schema export — the JSON files (app/schemas) let
// Room validate MIGRATION_2_3 against the real schema. KSP takes the
// location as an argument (the annotationProcessorOptions form is for
// kapt, not KSP).
ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
}

// The Robolectric test worker is a forked JVM: it needs the egress proxy
// settings explicitly (Gradle's own proxy config does not reach it).
// Credentials are read from the existing Gradle proxy config, not hardcoded.
tasks.withType<Test>().configureEach {
    // C-042 (Round 6): `f` is hoisted out of the apply block on purpose —
    // the gate below needs it, and a val declared inside apply {} is not
    // visible outside it.
    val f = listOf(
        file("/home/hatch/.gradle/gradle.properties"),
        file("/root/.gradle/gradle.properties")
    ).firstOrNull { it.exists() }
    val proxyProps = Properties().apply {
        if (f != null) f.inputStream().use { load(it) }
    }
    // C-042 (Round 6): the proxy system properties are set ONLY when a
    // proxy properties file actually exists on this machine (the `f !=
    // null` load above). On GitHub Actions there is no such file, so no
    // proxy properties are set at all — the previous unconditional
    // systemProperty calls pointed Robolectric's SDK-download JVM at
    // "hatch-egress-proxy", which does not resolve in CI
    // (UnknownHostException) and broke the test worker before any test
    // ran. java.net.preferIPv4Stack stays unconditional: it is a plain
    // JVM flag, not a proxy setting.
    if (f != null) {
        val proxyUser = proxyProps.getProperty("systemProp.https.proxyUser", "hatch-runtime")
        val proxyPass = proxyProps.getProperty("systemProp.https.proxyPassword", "")
        systemProperty("https.proxyHost", "hatch-egress-proxy")
        systemProperty("https.proxyPort", "3128")
        systemProperty("https.proxyUser", proxyUser)
        systemProperty("https.proxyPassword", proxyPass)
        systemProperty("http.proxyHost", "hatch-egress-proxy")
        systemProperty("http.proxyPort", "3128")
        systemProperty("http.proxyUser", proxyUser)
        systemProperty("http.proxyPassword", proxyPass)
    }
    systemProperty("java.net.preferIPv4Stack", "true")
}

// Roborazzi: keep goldens in the existing snapshots path so the
// CI zip/count steps and the visual-approval gate see the same folder.
roborazzi {
    outputDir.set(file("src/test/snapshots/images"))
}
