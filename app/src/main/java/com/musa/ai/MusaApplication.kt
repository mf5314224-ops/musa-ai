package com.musa.ai

import android.app.Application
import com.musa.ai.data.AgentLedger
import com.musa.ai.privacy.PiiRedactor

/**
 * Application class: owns the application-scoped singletons.
 *
 * - [llmRepository]: the one LiteRT-LM engine owner (never a ViewModel).
 * - [agentLedger]: the durable Room ledger for agent runs.
 * - [piiRedactor]: the PII gateway for the cloud fallback.
 *
 * The AgentRunner itself is built in the ViewModel, because it needs the
 * ViewModel's navigation and model-reply callbacks.
 */
class MusaApplication : Application() {

    val llmRepository: LlmEngineRepository by lazy { LlmEngineRepository(this) }

    val agentLedger: AgentLedger by lazy { AgentLedger(this) }

    val piiRedactor: PiiRedactor by lazy { PiiRedactor() }
}
