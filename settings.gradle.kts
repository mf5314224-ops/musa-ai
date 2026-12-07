pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // C-027 (Round 3) — JitPack hosts Tesseract4Android
        // (cz.adaptech.tesseract4android:tesseract4android:4.9.0);
        // it is not published on Maven Central / Google Maven.
        // repositoriesMode is FAIL_ON_PROJECT_REPOS, so this is the
        // only place a repository may be added.
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "MusaAI"
include(":app")
