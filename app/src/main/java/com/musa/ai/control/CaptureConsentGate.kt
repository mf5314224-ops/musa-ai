/*
 * C-028 — CaptureConsentGate: per-step capture-consent gate (answer to PASS_CARD_R2 Q3)
 * ============================================================================
 * Item:        C-028
 * Title:       CaptureConsentGate — per-step capture consent gate
 * Path:        app/src/main/java/com/musa/ai/control/CaptureConsentGate.kt
 * Decision:    (a) A FRESH SYSTEM CONSENT FOR EVERY CAPTURE STEP — the
 *              executive answer to Gemini Round 2 question 3 (PASS_CARD_R2.md
 *              Q3, previously unanswered). This file IS that answer, in code.
 *              (b) REJECTED — capture once and reuse the bitmap: the bitmap
 *              goes stale the moment the screen changes (a tap, a scroll, a
 *              new screen), so step 2 would OCR step 1's screen and tap the
 *              wrong place. A stale frame is worse than no frame: it acts
 *              on evidence that is no longer true.
 *              (c) REJECTED — drop capture and rely on the Accessibility
 *              node tree only: that deletes the whole capture layer
 *              (OCR C-019 / vision C-020) whenever the tree cannot see a
 *              target (canvas-drawn UI, WebView content, images). The tree
 *              stays the FIRST layer; capture stays the fallback layer, it
 *              is only reached through fresh consent.
 * Why (a) is the only correct one: on Android 14 (targetSdk 34) the
 *              MediaProjection permission token is single-use — after the
 *              first frame the projection is stopped and the same result
 *              cannot mint a second projection (MusaAccessibilityService
 *              .captureFrame disarms on acquire failure). There is no
 *              framework API to renew the token silently; only a new system
 *              dialog, shown from an Activity, mints a new one. So a plan
 *              with N capture steps needs up to N consents, one per step.
 * Why (a) must NOT be silent: each consent is a system dialog the owner
 *              must see and approve. This gate NEVER opens the dialog
 *              itself — it has no Activity, no Android import at all — it
 *              asks the Activity-side requester (CaptureConsentRequester,
 *              wired in CaptureServiceWiring.kt via CapturePermissionLauncher)
 *              and suspends until the owner answers. A denial is a clean
 *              "capture unavailable": the engine falls back to the node
 *              tree, and if that fails the step fails cleanly and the plan
 *              STOPS under rule 5e — it is never silently skipped.
 * Cost of (a): one system dialog per capture step (owner-visible, by
 *              design); per frame ~6 MB at 0.5x capture, released
 *              immediately — 0 MB / 0% battery held between steps, exactly
 *              as C-018 already measures. Cost of (b): 0 dialogs, but a
 *              wrong tap on a stale screen. Cost of (c): 0 dialogs, but the
 *              OCR/vision fallback disappears entirely.
 * Cap: at most DEFAULT_MAX_CONSENT_REQUESTS_PER_PLAN (3) consent requests
 *              per plan. After the cap the capture layer is DISABLED for
 *              the rest of that plan (logged, never retried) — no infinite
 *              consent loop, ever. resetForPlan() (called by
 *              ExecutionEngine.run at the start of each plan) re-arms it.
 * Dependencies: NONE. Pure Kotlin, no Android framework import, so the
 *              gate is unit-testable on the JVM (see CaptureConsentGateTest).
 * Integration steps:
 *   1. In the Activity, build the gate once with the wiring helper:
 *        val gate = createCaptureConsentGate(captureLauncher, this)
 *      Keep the launcher's onResult re-arming the service
 *      (MusaCaptureService.start(this)) — a granted consent that is not
 *      re-armed mints a token nobody uses, and the retry fails again.
 *   2. Pass the gate to the engine (nullable, last constructor arg):
 *        val engine = ExecutionEngine(service, auditLog, ocr, vision,
 *            shizukuShell, scope, captureConsentGate = gate)
 *      Without a gate the engine's behaviour is byte-for-byte the old
 *      one: captureFrame() null -> capture unavailable -> node-tree
 *      fallback -> step fails cleanly under rule 5e.
 *   3. No change to MusaAccessibilityService: captureFrame() still
 *      disarms on a spent token; the gate reads that state through
 *      service.isCapturing() (armed == token still usable).
 * Test:       CaptureConsentGateTest (pure JVM): grant -> step resumes;
 *              denial -> clean "capture unavailable"; cap exceeded ->
 *              layer disabled for the rest of the plan; usable token ->
 *              no consent request at all.
 *
 * UNVERIFIED notes (explicit, not silent):
 *   - No Gradle build was run in this round and no on-device test was
 *     run; the gate itself is pure Kotlin, the wiring uses only stable
 *     framework APIs present since API 26.
 *   - Whether MagicOS 11 throttles or adds an extra warning on repeated
 *     MediaProjection dialogs in one plan was not tested on-device.
 *   - Whether a second getMediaProjection() with the same result ever
 *     succeeds on this device was not tested on-device; the gate treats
 *     isCapturing()==false after a failed frame as "token spent".
 */

package com.musa.ai.control

/** State of the MediaProjection permission token, as the gate sees it. */
enum class CaptureTokenState {
    /** A permission result is armed and a frame can still be taken. */
    ARMED,

    /** The token was used once (Android 14 single-use rule) and is dead. */
    SPENT,

    /** No permission result is armed at all. */
    NOT_GRANTED
}

/** What the gate decided for one capture attempt. */
enum class ConsentDecision {
    /** The armed token is still usable: no dialog was shown. */
    READY,

    /** The owner granted a fresh consent; the token is armed again. */
    CONSENT_GRANTED,

    /** The owner denied the fresh consent; capture is unavailable. */
    CONSENT_DENIED,

    /** The per-plan consent cap was hit: capture is off for this plan. */
    CAPTURE_DISABLED
}

/**
 * Activity-side side of the gate. Implemented in CaptureServiceWiring.kt
 * (createCaptureConsentGate): shows the system screen-capture dialog from
 * the Activity via CapturePermissionLauncher, and — on grant — updates
 * CaptureSessionResult and re-arms the service (MusaCaptureService.start)
 * BEFORE returning true, so the engine's retry finds a live token.
 * Returns true only when the owner granted AND the grant was re-armed.
 * This interface is the only place a system dialog is ever shown; the
 * gate itself never opens one.
 */
fun interface CaptureConsentRequester {
    suspend fun requestFreshConsent(): Boolean
}

/**
 * Per-step capture-consent gate. Pure Kotlin, no Android dependency.
 *
 * The engine calls [ensureFreshGrant] only AFTER a captureFrame() returned
 * null (i.e. only when capture actually failed). The gate first checks
 * whether the token is still usable — a transient failure with the token
 * intact needs no dialog — and only then spends one of the plan's consent
 * requests on the Activity requester.
 */
class CaptureConsentGate(
    private val requester: CaptureConsentRequester? = null,
    private val maxConsentRequestsPerPlan: Int = DEFAULT_MAX_CONSENT_REQUESTS_PER_PLAN
) {

    companion object {
        /** Consent requests per plan before the capture layer is disabled. */
        const val DEFAULT_MAX_CONSENT_REQUESTS_PER_PLAN = 3
    }

    @Volatile
    var tokenState: CaptureTokenState = CaptureTokenState.NOT_GRANTED
        private set

    /** Consent requests already spent in the current plan. */
    @Volatile
    var requestsUsedInPlan: Int = 0
        private set

    /** True once the per-plan cap was hit; reset only by [resetForPlan]. */
    @Volatile
    var isCaptureDisabledForPlan: Boolean = false
        private set

    /** Starts a new plan: fresh consent budget, capture layer re-enabled. */
    fun resetForPlan() {
        requestsUsedInPlan = 0
        isCaptureDisabledForPlan = false
        tokenState = CaptureTokenState.NOT_GRANTED
    }

    /** Records that the armed token was consumed (Android 14 single-use). */
    fun noteTokenSpent() {
        tokenState = CaptureTokenState.SPENT
    }

    /** Records that a fresh grant was armed. */
    fun noteGranted() {
        tokenState = CaptureTokenState.ARMED
    }

    /** Records that no grant is armed (denial, or service disarmed). */
    fun noteNotGranted() {
        tokenState = CaptureTokenState.NOT_GRANTED
    }

    /**
     * Ensures a usable capture token, asking the owner for a fresh consent
     * only when needed. [isTokenUsable] is evaluated first (the engine
     * passes `service::isCapturing`): when it is true the token survived
     * the failed frame and the decision is [ConsentDecision.READY] with
     * no dialog shown and no budget spent.
     *
     * When the token is spent and the cap is not hit, one budget unit is
     * spent and the requester is awaited. A grant returns
     * [ConsentDecision.CONSENT_GRANTED]; a denial returns
     * [ConsentDecision.CONSENT_DENIED] (the engine then reports "capture
     * unavailable" and falls back to the node tree — never a silent skip).
     * When the cap is hit the layer is disabled for the rest of the plan
     * and the decision is [ConsentDecision.CAPTURE_DISABLED]; the
     * requester is NOT called again. A gate with no requester can never
     * ask, so it returns CONSENT_DENIED without spending budget.
     * Never throws for a requester failure: a throwing requester counts
     * as a denial.
     */
    suspend fun ensureFreshGrant(isTokenUsable: () -> Boolean): ConsentDecision {
        if (isCaptureDisabledForPlan) return ConsentDecision.CAPTURE_DISABLED
        if (isTokenUsable()) {
            tokenState = CaptureTokenState.ARMED
            return ConsentDecision.READY
        }
        noteTokenSpent()
        if (requestsUsedInPlan >= maxConsentRequestsPerPlan) {
            isCaptureDisabledForPlan = true
            return ConsentDecision.CAPTURE_DISABLED
        }
        val currentRequester = requester ?: return ConsentDecision.CONSENT_DENIED
        requestsUsedInPlan++
        val granted = try {
            currentRequester.requestFreshConsent()
        } catch (e: Exception) {
            false
        }
        return if (granted) {
            noteGranted()
            ConsentDecision.CONSENT_GRANTED
        } else {
            noteNotGranted()
            ConsentDecision.CONSENT_DENIED
        }
    }
}
