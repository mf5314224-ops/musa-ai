package com.musa.ai

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.rules.TestName
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import com.musa.ai.memory.ChecklistUiItem
import com.musa.ai.memory.MacroEntity
import com.musa.ai.memory.MacroStep
import com.musa.ai.memory.MemoryRecall
import com.musa.ai.memory.TipEntity
import com.musa.ai.memory.serializeMacroSteps
import com.musa.ai.metrics.BenchmarkResult
import com.musa.ai.metrics.GenerationTrace
import com.musa.ai.metrics.MetricsSnapshot
import com.musa.ai.ui.theme.MusaColors
import com.musa.ai.voice.VoiceScreen
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Rule
import org.junit.Test
import java.io.File

/**
 * Renders the real app screens to PNG with Roborazzi (Robolectric
 * Native Graphics, no emulator) so the layout can be checked visually. This VM has no KVM,
 * so the Android emulator cannot boot here.
 *
 * Snapshots are recorded with the `recordRoborazziDebug` Gradle task into
 * app/src/test/snapshots/images/.
 *
 * Dark variants (themed(dark = true)) use the app's real dark palette
 * from Theme.kt (MusaDarkColors via MusaColors) — the same
 * darkColorScheme MusaTheme applies on the device. The light path is
 * unchanged from the original 5 tests. The framework theme itself stays
 * on the light framework theme; only the Compose colour scheme flips,
 * which is what the app's screens actually read.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w393dp-h851dp-xxhdpi")
class RoborazziScreenshotTest {

    /**
     * No golden snapshots are committed in this repo (app/src/test/
     * snapshots/ does not exist; CI only zips record output as an
     * artifact), so a verify run fails all 21 tests on missing goldens
     * and a plain testDebugUnitTest run renders for
     * no assertion at all. Run only when recording (recordRoborazziDebug
     * sets roborazzi.test.record) or when verifying against goldens that
     * actually exist; otherwise skip instead of failing. Once the
     * recorded snapshots are committed, verify runs automatically and
     * this guard can be deleted.
     */
    // @BeforeClass, not @Before: the compose @Rule wraps @Before, so
    // an assumption there would still pay Robolectric setup before skipping.
    companion object {
        @BeforeClass
        @JvmStatic
        fun requireRecordModeOrCommittedGoldens() {
            val recording = System.getProperty("roborazzi.test.record") == "true"
            val verifying = System.getProperty("roborazzi.test.verify") == "true"
            val goldens = File("src/test/snapshots/images")
                .walkTopDown().any { it.isFile && it.extension == "png" }
            assumeTrue(
                "Roborazzi: skipped (not recording, and no committed goldens to verify)",
                recording || (verifying && goldens)
            )
        }
    }

    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val testName = TestName()

    private fun themed(dark: Boolean = false, content: @Composable () -> Unit) {
        composeRule.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                if (dark) {
                    MaterialTheme(
                        colorScheme = darkColorScheme(
                            background = MusaColors.BackgroundDark,
                            surface = MusaColors.SurfaceDark,
                            surfaceVariant = MusaColors.SurfaceVariantDark,
                            primary = MusaColors.AccentIndigo,
                            onPrimary = Color.White,
                            secondary = MusaColors.AccentSky,
                            tertiary = MusaColors.AccentSky,
                            onSurface = MusaColors.TextPrimaryDark,
                            onSurfaceVariant = MusaColors.TextSecondaryDark,
                            error = MusaColors.EmergencyRed,
                            onError = Color.White,
                            outline = MusaColors.GlassBorder,
                            outlineVariant = MusaColors.GlassBorder
                        )
                    ) {
                        // The framework theme stays light, so paint the
                        // dark background explicitly — otherwise the
                        // window background behind the content stays
                        // white and the "dark" snapshot proves nothing.
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background)
                        ) {
                            content()
                        }
                    }
                } else {
                    MaterialTheme(
                        colorScheme = lightColorScheme(
                            background = MusaBackground,
                            surface = MusaCard,
                            primary = MusaPrimary
                        )
                    ) {
                        content()
                    }
                }
            }
        }
        composeRule.onRoot()
            .captureRoboImage("${testName.methodName}.png")
    }

    private fun sampleChatState() = ChatUiState(
        messages = listOf(
            ChatMessage(id = 1, role = Role.USER, text = "احسب 15% من 850"),
            ChatMessage(
                id = 2, role = Role.MODEL,
                text = "15% من 850 = 127.5",
                source = Source.ON_DEVICE,
                stats = GenStats(elapsedMs = 1240, chars = 18)
            ),
            ChatMessage(id = 3, role = Role.USER, text = "الساعة كام دلوقتي؟"),
            ChatMessage(
                id = 4, role = Role.MODEL,
                text = "الساعة الآن 05:30.",
                source = Source.ON_DEVICE,
                stats = GenStats(elapsedMs = 860, chars = 16)
            )
        ),
        input = "ما هو",
        selectedModel = ModelCatalog.QWEN_06B,
        downloadedIds = setOf(ModelCatalog.QWEN_06B.id),
        engineState = EngineState.READY
    )

    private fun sampleMemoryState() = ChatUiState(
        checklist = listOf(
            ChecklistUiItem(text = "احسب 15% من 850", status = "DONE"),
            ChecklistUiItem(text = "اعرض النتيجة مع الخطوات", status = "IN_PROGRESS"),
            ChecklistUiItem(text = "احفظ النتيجة في الذاكرة", status = "TODO")
        ),
        tips = listOf(
            TipEntity(
                id = 1,
                triggerKeywords = "احسب النسبة",
                wrongBehavior = "يعطي النتيجة بدون خطوات",
                correctBehavior = "يعرض خطوات الحساب أولاً ثم النتيجة",
                useCount = 3,
                createdAtMs = 1765000000000L,
                lastUsedMs = 1765100000000L
            )
        ),
        macros = listOf(
            MacroEntity(
                id = 1,
                name = "حساب نسبة مئوية",
                createdAtMs = 1765000000000L,
                stepsJson = serializeMacroSteps(
                    listOf(
                        MacroStep("CALCULATE", "{}"),
                        MacroStep("ANSWER", "{}")
                    )
                )
            )
        ),
        lastCompletedRunId = "run-1",
        memorySearchResults = listOf(
            MemoryRecall(
                text = "حساب نسبة مئوية من مبلغ — آخر مهمة مكتملة",
                score = 0.87,
                createdAtMs = 1765000000000L
            )
        )
    )

    private fun sampleDashboardSnapshot() = MetricsSnapshot(
        runsTotal = 12,
        runsCompleted = 10,
        stepsTotal = 48,
        stepsDone = 44,
        successRate = 44.0 / 48.0,
        stepLatencyP50Ms = 820,
        stepLatencyP90Ms = 1450,
        stepLatencyMeanMs = 910.0,
        runDurationMeanMs = 5200.0,
        firstResponseLatencyMs = 1240,
        firstResponseLatencyMeanMs = 1100.0,
        voiceFirstAudioLatencyMs = 980,
        voiceFirstAudioLatencyMeanMs = 1050.0
    )

    private fun sampleBenchmarkResults() = listOf(
        BenchmarkResult(
            taskId = "calc-1",
            name = "حساب نسبة مئوية",
            passed = true,
            durationMs = 1240,
            summary = "15% من 850 = 127.5"
        ),
        BenchmarkResult(
            taskId = "time-1",
            name = "الوقت الحالي",
            passed = true,
            durationMs = 860,
            summary = "أجاب بالوقت الصحيح"
        ),
        BenchmarkResult(
            taskId = "nav-1",
            name = "تنقّل للإعدادات",
            passed = false,
            durationMs = -1,
            summary = "انتهت المهلة قبل إتمام التنقّل"
        )
    )

    private fun sampleTrace() = GenerationTrace(
        requestId = "req-1",
        conversationId = "conv-1",
        modelId = ModelCatalog.QWEN_17B.id,
        cloudModelId = null,
        route = "AGENT_TASK",
        thinkingEnabled = true,
        startTimeMs = 1765100000000L,
        firstTokenTimeMs = 1765100001240L,
        finishTimeMs = 1765100002100L,
        rawCharCount = 260,
        visibleCharCount = 18,
        emptyFinal = false,
        toolCallCount = 1,
        errorType = null,
        finishReason = "COMPLETED",
        thinkingWas = true,
        retryAttempt = 0,
        retryReason = null,
        thoughtChars = 240,
        thinkingMs = 820,
        cloudElapsedMs = null,
        cloudAttempts = null,
        plannerInput = "احسب 15% من 850",
        plannerOutput = "خطوة حساب واحدة",
        operatorAction = "CALCULATE",
        toolName = "calculator",
        toolResult = "127.5",
        reflectorInput = null,
        reflectorOutput = null,
        displayedFinalOutput = "15% من 850 = 127.5",
        timestampMs = 1765100002100L
    )

    @Test
    fun chatScreen_withMessages() {
        val state = sampleChatState()
        themed {
            ChatScreen(
                state = state,
                onInputChange = {},
                onSend = {},
                onNewChat = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun chatScreen_empty() {
        val state = ChatUiState(
            selectedModel = ModelCatalog.QWEN_06B,
            downloadedIds = setOf(ModelCatalog.QWEN_06B.id),
            engineState = EngineState.READY
        )
        themed {
            ChatScreen(
                state = state,
                onInputChange = {},
                onSend = {},
                onNewChat = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun downloadScreen_firstRun() {
        themed {
            DownloadScreen(
                models = ModelCatalog.ALL,
                downloadedIds = emptySet(),
                downloadState = DownloadState.Idle,
                downloadingModelId = null,
                resumedBytes = emptyMap(),
                onDownload = {},
                onCancelDownload = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun downloadScreen_downloading() {
        themed {
            DownloadScreen(
                models = ModelCatalog.ALL,
                downloadedIds = emptySet(),
                downloadState = DownloadState.Downloading(
                    downloadedBytes = 120L * 1024 * 1024,
                    totalBytes = 328L * 1024 * 1024
                ),
                downloadingModelId = ModelCatalog.QWEN_06B.id,
                resumedBytes = emptyMap(),
                onDownload = {},
                onCancelDownload = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun settingsScreen() {
        val state = ChatUiState(
            selectedModel = ModelCatalog.QWEN_17B,
            downloadedIds = setOf(
                ModelCatalog.QWEN_06B.id,
                ModelCatalog.QWEN_17B.id
            ),
            backend = BackendChoice.AUTO_GPU,
            thinkingEnabled = true,
            cloudEnabled = false,
            geminiKey = "",
            hfToken = ""
        )
        themed {
            SettingsScreen(
                state = state,
                onBack = {},
                onSelectModel = {},
                onDownloadModel = {},
                onDeleteModel = {},
                onBackendChange = {},
                onThinkingChange = {},
                onCloudChange = { _, _ -> },
                onHfTokenChange = {}
            )
        }
    }

    // ---- Plan §3-هـ: missing screens (light) ----

    @Test
    fun memoryScreen_populated() {
        val state = sampleMemoryState()
        themed {
            MemoryScreen(
                state = state,
                onBack = {},
                onDeleteTip = {},
                onAddTip = { _, _, _ -> },
                onDeleteMacro = {},
                onRunMacro = {},
                onSaveLastRunAsMacro = {},
                onSearchMemory = {}
            )
        }
    }

    @Test
    fun memoryScreen_empty() {
        themed {
            MemoryScreen(
                state = ChatUiState(),
                onBack = {},
                onDeleteTip = {},
                onAddTip = { _, _, _ -> },
                onDeleteMacro = {},
                onRunMacro = {},
                onSaveLastRunAsMacro = {},
                onSearchMemory = {}
            )
        }
    }

    @Test
    fun voiceScreen_noKey() {
        // No Gemini key: the screen shows the plain "needs a key" card
        // and points to Settings. The session is never started, so no
        // mic, network, or audio is touched during the snapshot.
        themed {
            VoiceScreen(
                apiKey = "",
                onBack = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun voiceScreen_withKey() {
        // Fake placeholder key, never a real key: the mic button renders
        // idle with an empty transcript. Recording never auto-starts —
        // it only starts on a mic tap, which this test never performs.
        themed {
            VoiceScreen(
                apiKey = "test-key-for-snapshot-only",
                onBack = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun dashboardScreen_empty() {
        themed {
            ProofDashboardScreen(
                snapshot = null,
                benchmarkResults = emptyList(),
                benchmarkRunning = false,
                onBack = {},
                onRunBenchmark = {}
            )
        }
    }

    @Test
    fun dashboardScreen_withData() {
        themed {
            ProofDashboardScreen(
                snapshot = sampleDashboardSnapshot(),
                benchmarkResults = sampleBenchmarkResults(),
                benchmarkRunning = false,
                onBack = {},
                onRunBenchmark = {},
                recentTraces = listOf(sampleTrace())
            )
        }
    }

    @Test
    fun dashboardScreen_benchmarkRunning() {
        themed {
            ProofDashboardScreen(
                snapshot = sampleDashboardSnapshot(),
                benchmarkResults = sampleBenchmarkResults().take(2),
                benchmarkRunning = true,
                onBack = {},
                onRunBenchmark = {}
            )
        }
    }

    @Test
    fun downloadScreen_error() {
        themed {
            DownloadScreen(
                models = ModelCatalog.ALL,
                downloadedIds = emptySet(),
                downloadState = DownloadState.Error(
                    "تعذّر الاتصال بالخادم — تحقق من الإنترنت وحاول مجدداً"
                ),
                downloadingModelId = null,
                resumedBytes = emptyMap(),
                onDownload = {},
                onCancelDownload = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun downloadScreen_paused() {
        // C-047 paused state: the Cancelled state carries its model id,
        // so the card still shows the kept bytes after
        // downloadingModelId is cleared, and the button reads
        // "استكمال التحميل" (resume), not "تحميل".
        themed {
            DownloadScreen(
                models = ModelCatalog.ALL,
                downloadedIds = emptySet(),
                downloadState = DownloadState.Cancelled(
                    modelId = ModelCatalog.QWEN_06B.id,
                    downloadedBytes = 120L * 1024 * 1024,
                    totalBytes = 328L * 1024 * 1024
                ),
                downloadingModelId = null,
                resumedBytes = mapOf(
                    ModelCatalog.QWEN_06B.id to 120L * 1024 * 1024
                ),
                onDownload = {},
                onCancelDownload = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun settingsScreen_cloudEnabled() {
        val state = ChatUiState(
            selectedModel = ModelCatalog.QWEN_17B,
            downloadedIds = setOf(
                ModelCatalog.QWEN_06B.id,
                ModelCatalog.QWEN_17B.id
            ),
            backend = BackendChoice.AUTO_GPU,
            thinkingEnabled = true,
            cloudEnabled = true,
            geminiKey = "test-gemini-key-placeholder",
            hfToken = "hf_test_token_placeholder"
        )
        themed {
            SettingsScreen(
                state = state,
                onBack = {},
                onSelectModel = {},
                onDownloadModel = {},
                onDeleteModel = {},
                onBackendChange = {},
                onThinkingChange = {},
                onCloudChange = { _, _ -> },
                onHfTokenChange = {}
            )
        }
    }

    // ---- Plan §2-ي: dark-mode variants ----

    @Test
    fun chatScreen_withMessages_dark() {
        val state = sampleChatState()
        themed(dark = true) {
            ChatScreen(
                state = state,
                onInputChange = {},
                onSend = {},
                onNewChat = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun downloadScreen_firstRun_dark() {
        themed(dark = true) {
            DownloadScreen(
                models = ModelCatalog.ALL,
                downloadedIds = emptySet(),
                downloadState = DownloadState.Idle,
                downloadingModelId = null,
                resumedBytes = emptyMap(),
                onDownload = {},
                onCancelDownload = {},
                onOpenSettings = {}
            )
        }
    }

    @Test
    fun settingsScreen_dark() {
        val state = ChatUiState(
            selectedModel = ModelCatalog.QWEN_17B,
            downloadedIds = setOf(
                ModelCatalog.QWEN_06B.id,
                ModelCatalog.QWEN_17B.id
            ),
            backend = BackendChoice.AUTO_GPU,
            thinkingEnabled = true,
            cloudEnabled = false,
            geminiKey = "",
            hfToken = "",
            darkMode = DarkModePreference.DARK
        )
        themed(dark = true) {
            SettingsScreen(
                state = state,
                onBack = {},
                onSelectModel = {},
                onDownloadModel = {},
                onDeleteModel = {},
                onBackendChange = {},
                onThinkingChange = {},
                onCloudChange = { _, _ -> },
                onHfTokenChange = {}
            )
        }
    }

    @Test
    fun memoryScreen_populated_dark() {
        val state = sampleMemoryState()
        themed(dark = true) {
            MemoryScreen(
                state = state,
                onBack = {},
                onDeleteTip = {},
                onAddTip = { _, _, _ -> },
                onDeleteMacro = {},
                onRunMacro = {},
                onSaveLastRunAsMacro = {},
                onSearchMemory = {}
            )
        }
    }

    @Test
    fun dashboardScreen_withData_dark() {
        themed(dark = true) {
            ProofDashboardScreen(
                snapshot = sampleDashboardSnapshot(),
                benchmarkResults = sampleBenchmarkResults(),
                benchmarkRunning = false,
                onBack = {},
                onRunBenchmark = {},
                recentTraces = listOf(sampleTrace())
            )
        }
    }

    @Test
    fun voiceScreen_noKey_dark() {
        themed(dark = true) {
            VoiceScreen(
                apiKey = "",
                onBack = {},
                onOpenSettings = {}
            )
        }
    }
}
