package com.musa.ai.debate

import android.content.Context
import com.musa.ai.MusaApplication
import kotlinx.coroutines.CoroutineScope
import java.io.File

// ============================================================================
// C-010 — DebateIntegration: ServiceLocator + MusaApplication wiring
// ----------------------------------------------------------------------------
// Number:       C-010
// Title:        DebateIntegration — DebateServiceLocator + MusaApplication
//               wiring (construct once, register, wire stop buttons,
//               enqueue keep-alive) + manifest entries as a documented
//               constant (AndroidManifest.xml is NOT edited here)
// Path:         app/src/main/java/com/musa/ai/debate/DebateIntegration.kt
// Problem:      C-001…C-009 define the loop, the stops, the cost tracker,
//               the UI, the log, the modes and the review gate — but
//               nothing wires them together. Without one integration
//               point, each caller constructs its own orchestrator, the
//               foreground service finds no instance, the stop buttons
//               talk to a different controller than the loop reads, and
//               the keep-alive is never enqueued. This item is that one
//               integration point: construct once, register once, wire
//               the stop buttons to the same instances, enqueue the
//               keep-alive once. It also carries the complete manifest
//               list as a documented constant — the manifest itself is
//               NOT edited by this file, by the task's rule.
// Dependencies: C-001 DebateOrchestrator / MiddlemanCriticClient /
//               SearchReplaceFileApplier / OnDeviceTestRunner, C-002
//               DebateStore / DebateScheduler / DebateForegroundService /
//               DebateServiceLocator, C-003 DebateTaskQueue, C-004
//               DebateStopController, C-005 DebateCostTracker, C-008
//               DebateMode, C-009 OwnerChangeReviewGate. No new dependency.
//               WorkManager is still the C-002 open item: DebateScheduler
//               does not compile until androidx.work:work-runtime-ktx is
//               added (version to verify, see the design doc §10).
// Integration:  1) In MusaApplication.onCreate (NOT edited here — the
//               call site below is the wiring the app owner adds):
//               val debate = DebateIntegration.install(application)
//               2) Add the MANIFEST_ENTRIES below to AndroidManifest.xml
//               (not edited here). 3) Add the WorkManager dependency
//               (C-002). 4) From the debate screen, pass
//               debate.orchestrator.stopController and
//               debate.orchestrator.costTracker to DebateStopCostScreen
//               (C-006) — the same instances the loop reads.
// Test:         Unit test (Robolectric, already in the app): install()
//               twice returns the same orchestrator instance (construct
//               once); after install, DebateServiceLocator
//               .orchestratorProvider returns that instance; the stop
//               controller the UI receives is the same object the
//               orchestrator reads (assertSame); MANIFEST_ENTRIES
//               contains the foreground-service permission, the
//               dataSync permission, RECEIVE_BOOT_COMPLETED,
//               POST_NOTIFICATIONS, the service entry and the receiver
//               entry (6 entries).
// Security / performance note: install() constructs exactly one
//               orchestrator and registers it once; a second call is a
//               no-op, so two loops can never run against the same Room
//               resume point. No API key, token or credential is read,
//               stored or sent here: the middleman base URL comes from
//               DebateConfig supplied by the caller at runtime.
//               MANIFEST_ENTRIES is documentation, not code that edits
//               the manifest — the manifest change itself is a human
//               step, reviewed like any other.
// Impact (numbers): 1 orchestrator instance (was: unbounded if every
//               caller constructed one); 1 registration; 1 keep-alive
//               enqueue (KEEP policy, 15 min minimum); 6 manifest entries
//               listed in one place; 0 files edited outside the debate
//               package by this item.
// Gemini Round 1 fixes (2026-12-06, second Round 2 pass): install()
//               now uses DebateStore.getInstance() (the process singleton
//               — flaw 6b, no new RoomDatabase per worker tick) and takes
//               an optional proposalGenerator that is passed to the
//               orchestrator (flaw 8). The app layer wires it with
//               LocalModelProposalGenerator(llmRepository, modelProvider)
//               where modelProvider returns the loaded ModelInfo (or null
//               when none is loaded); model selection is owned by the app
//               layer, so install() never guesses which model to use.
//               With no generator, proposals come from the labelled
//               template fallback.
// ============================================================================

/**
 * The single debate installation for the app. Constructed once by
 * [DebateIntegration.install]; every screen, service and worker reads
 * the same instances from here.
 */
data class DebateInstallation(
    val orchestrator: DebateOrchestrator,
    val store: DebateStore,
    val taskQueue: DebateTaskQueue,
    val stopController: DebateStopController,
    val costTracker: DebateCostTracker,
    val modeSelector: DebateModeSelector,
    val changeReviewGate: OwnerChangeReviewGate,
    /** The critic transport actually in use (in-app or middleman). */
    val criticClient: CriticClient
)

object DebateIntegration {

    /**
     * Complete manifest list for the debate loop. DOCUMENTED CONSTANT
     * ONLY — this file does not edit AndroidManifest.xml. Add each entry
     * to the manifest as a human-reviewed step (see the design doc §10
     * for the same list with the WorkManager status).
     */
    val MANIFEST_ENTRIES: List<String> = listOf(
        "<uses-permission android:name=\"android.permission.FOREGROUND_SERVICE\" />",
        "<uses-permission android:name=\"android.permission.FOREGROUND_SERVICE_DATA_SYNC\" />",
        "<uses-permission android:name=\"android.permission.RECEIVE_BOOT_COMPLETED\" />",
        "<uses-permission android:name=\"android.permission.POST_NOTIFICATIONS\" />",
        "<service android:name=\".debate.DebateForegroundService\" android:foregroundServiceType=\"dataSync\" android:exported=\"false\" />",
        "<receiver android:name=\".debate.DebateBootReceiver\" android:exported=\"true\"><intent-filter><action android:name=\"android.intent.action.BOOT_COMPLETED\" /></intent-filter></receiver>"
    )

    @Volatile
    private var installation: DebateInstallation? = null

    /**
     * Constructs the debate loop once and registers it with
     * DebateServiceLocator (C-002) so DebateForegroundService and
     * DebateWorker find it. A second call returns the first
     * installation unchanged. The middleman base URL and the ChatGPT
     * model id come from [config] supplied by the caller at runtime —
     * there is no default URL and no API key here.
     *
     * MusaApplication wiring (call site, NOT edited by this file):
     *   override fun onCreate() {
     *       super.onCreate()
     *       DebateIntegration.install(this, DebateConfig(
     *           middlemanBaseUrl = <owner-supplied URL>,
     *           chatGptModel = <owner-supplied model id>
     *       ))
     *   }
     * The source root for the on-device code applier / test runner is
     * the app's files dir by default; on a build machine pass the real
     * source root instead.
     *
     * Proposal generation (Gemini Round 1 flaw 8): pass
     * [proposalGenerator] to get real local-model proposals:
     *   LocalModelProposalGenerator(
     *       repository = llmRepository,                 // MusaApplication.llmRepository
     *       modelProvider = { currentlyLoadedModelOrNull } // app layer owns model selection
     *   )
     * With null (the default), proposals come from the fixed template
     * and every round is labelled template-fallback in the log.
     */
    fun install(
        application: MusaApplication,
        config: DebateConfig,
        scope: CoroutineScope,
        sourceRoot: File = application.filesDir,
        proposalGenerator: ProposalGenerator? = null,
        // In-app mode passes InAppCriticClient; default keeps the
        // middleman transports (options 1/2) available unchanged.
        criticClient: CriticClient = MiddlemanCriticClient(config.middlemanBaseUrl)
    ): DebateInstallation {
        installation?.let { return it }
        val context: Context = application.applicationContext
        val store = DebateStore.getInstance(context)
        val taskQueue = DebateTaskQueue()
        val stopController = DebateStopController()
        val costTracker = DebateCostTracker(
            ceilingUsd = config.costCeilingUsd,
            stopOnUnknownCost = config.stopOnUnknownCost
        )
        val modeSelector = DebateModeSelector(config.mode)
        val changeReviewGate = OwnerChangeReviewGate()
        val orchestrator = DebateOrchestrator(
            context = context,
            config = config,
            debateStore = store,
            taskQueue = taskQueue,
            criticClient = criticClient,
            codeApplier = SearchReplaceFileApplier(sourceRoot),
            testRunner = OnDeviceTestRunner(sourceRoot),
            scope = scope,
            proposalGenerator = proposalGenerator,
            costGuard = DebateGuards.CostGuard(ceilingUsd = config.costCeilingUsd),
            stopController = stopController,
            costTracker = costTracker,
            changeReviewGate = changeReviewGate,
            mode = config.mode
        )
        val built = DebateInstallation(
            orchestrator = orchestrator,
            store = store,
            taskQueue = taskQueue,
            stopController = stopController,
            costTracker = costTracker,
            modeSelector = modeSelector,
            changeReviewGate = changeReviewGate,
            criticClient = criticClient
        )
        installation = built
        DebateServiceLocator.orchestratorProvider = { orchestrator }
        return built
    }

    /** Returns the installation, or null when install() was never called. */
    fun current(): DebateInstallation? = installation

    /**
     * Starts the debate: enqueues the WorkManager keep-alive once
     * (KEEP policy) and starts the foreground service, which starts
     * the loop from the saved resume point. In BATCH mode the caller
     * passes the defined list; in CONTINUOUS mode pass emptyList()
     * and the loop refills from real sources (C-003).
     */
    fun startDebate(context: Context, mode: DebateMode, batchItems: List<DebateItem> = emptyList()) {
        val built = installation ?: return
        DebateScheduler.enqueueKeepAlive(context)
        if (mode == DebateMode.BATCH) {
            built.orchestrator.startBatch(batchItems)
        } else {
            built.orchestrator.mode = DebateMode.CONTINUOUS
            built.orchestrator.start()
        }
        DebateForegroundService.start(context)
    }

    /**
     * Wires the three debate-stop buttons to the SAME controller the
     * loop reads. Returns the three actions in order (Stop Now, Stop
     * After Round, Pause) plus Resume, so a screen can bind them
     * without constructing a second controller by mistake.
     */
    fun stopActions(): DebateStopActions {
        val built = installation ?: throw IllegalStateException(
            "DebateIntegration.install() must be called before stopActions()"
        )
        return DebateStopActions(
            stopNow = { built.orchestrator.requestStopNow() },
            stopAfterRound = { built.orchestrator.requestStopAfterRound() },
            pause = { built.orchestrator.requestPause() },
            resume = { built.orchestrator.resume() }
        )
    }

    /** For tests only: clears the single installation so a fresh install() can run. */
    fun resetForTest() {
        installation = null
        DebateServiceLocator.orchestratorProvider = null
    }
}

/** The four debate-stop actions, bound to the single installed orchestrator. */
data class DebateStopActions(
    val stopNow: () -> Unit,
    val stopAfterRound: () -> Unit,
    val pause: () -> Unit,
    val resume: () -> Unit
)
