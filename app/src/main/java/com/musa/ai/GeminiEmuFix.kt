package com.musa.ai

/**
 * Gemini emulator fix (2026-12-15, Mahmoud order: implement Gemini's
 * solution literally, ignore nothing).
 *
 * Gemini assumed a ModelManager.setDebugFixtureDownloadUrl(...) +
 * WorkManager architecture. The real app downloads through
 * ChatViewModel.downloadModel -> DownloadFlow -> ModelManager.download
 * (resumable .part + Range), so the fixture override lives here and
 * ChatViewModel passes an effective ModelInfo copy into the SAME real
 * download pipeline. Nothing is faked: the fixture proves
 * تحميل -> إيقاف مؤقت -> استئناف -> اكتمال against a local HTTP server
 * on the CI runner; it never claims the 2.75 GB model downloaded
 * (isDownloaded still requires the catalog size, so fixture bytes can
 * never be presented or loaded as the real model).
 *
 * Safety: only loopback / emulator-host URLs are accepted
 * (http://10.0.2.2: or http://127.0.0.1:), validated here AND in
 * MainActivity, and network_security_config permits cleartext ONLY to
 * those two hosts. A fixture URL can therefore never point the app at
 * the internet. BuildConfig.DEBUG is not generated in this project
 * (buildFeatures.buildConfig is off), so the prefix allowlist is the
 * gate instead of Gemini's DEBUG check.
 */
object DebugFixture {
    const val EXTRA_URL = "musa_fixture_download_url"

    @Volatile
    private var fixtureUrl: String? = null

    /** True when launched with musa_emulator_safe_mode (CI emulator). */
    @Volatile
    var emulatorSafeMode: Boolean = false
        private set

    fun setEmulatorSafeMode(value: Boolean) {
        emulatorSafeMode = value
    }

    /** Pure validation, unit-tested. Loopback/emulator host only. */
    fun isAllowedFixtureUrl(url: String?): Boolean {
        val u = url?.trim().orEmpty()
        return u.startsWith("http://10.0.2.2:") || u.startsWith("http://127.0.0.1:")
    }

    /** Gemini: setDebugFixtureDownloadUrl — rejects anything not allowed. */
    fun setDebugFixtureDownloadUrl(url: String?) {
        fixtureUrl = url?.trim()?.takeIf { isAllowedFixtureUrl(it) }
    }

    fun fixtureUrl(): String? = fixtureUrl

    fun isFixtureMode(): Boolean = fixtureUrl != null

    /**
     * The model actually handed to the real download pipeline. In
     * fixture mode only the URL changes and sizeBytes drops to 0 so
     * ModelManager trusts the server-declared Content-Length /
     * Content-Range total (the fixture's real size) instead of the
     * 2.75 GB catalog size. File name stays the model's, so .part /
     * pause / resume / finalize all run the production code path.
     * Outside fixture mode the catalog model is returned unchanged.
     */
    fun effectiveModel(model: ModelInfo): ModelInfo {
        val url = fixtureUrl ?: return model
        return model.copy(url = url, sizeBytes = 0L)
    }

    /**
     * Gemini: in emulator safe mode with no fixture server, a download
     * tap must end in an explicit persistent error, never a silent
     * drop. Returns the Arabic error to show, or null to proceed.
     */
    fun safeModeOfflineError(): String? =
        if (emulatorSafeMode && fixtureUrl == null)
            "فشل التحميل: الشبكة معطلة في وضع المحاكي الآمن."
        else null
}
