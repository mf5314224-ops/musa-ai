import java.util.Properties

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("com.google.devtools.ksp") version "2.3.10"
    id("app.cash.paparazzi") version "1.3.5"
}

android {
    namespace = "com.musa.ai"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.musa.ai"
        minSdk = 26
        targetSdk = 34
        versionCode = 4
        versionName = "2.2.0"

        vectorDrawables {
            useSupportLibrary = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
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
    // Verdict 3(b): Migration tests run against a real DB.
    testImplementation("androidx.room:room-testing:2.8.5")
    // Phase 3.0 — OkHttp for the Gemini Live WebSocket (full-duplex voice).
    // 4.12.0 is the stable release; no other new dependency is allowed.
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.11.1")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("app.cash.paparazzi:paparazzi:1.3.5")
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
    val proxyProps = Properties().apply {
        val candidates = listOf(
            file("/home/hatch/.gradle/gradle.properties"),
            file("/root/.gradle/gradle.properties")
        )
        val f = candidates.firstOrNull { it.exists() }
        if (f != null) f.inputStream().use { load(it) }
    }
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
    systemProperty("java.net.preferIPv4Stack", "true")
}
