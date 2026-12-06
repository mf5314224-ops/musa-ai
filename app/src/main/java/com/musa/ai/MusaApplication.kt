package com.musa.ai

import android.app.Application
import com.musa.ai.data.AgentLedger
import com.musa.ai.data.ChatHistoryStore
import com.musa.ai.memory.MemoryStore
import com.musa.ai.metrics.MetricsStore
import com.musa.ai.privacy.PiiRedactor

/**
 * Application class: owns the application-scoped singletons.
 *
 * - [llmRepository]: the one LiteRT-LM engine owner (never a ViewModel).
 * - [agentLedger]: the durable Room ledger for agent runs.
 * - [piiRedactor]: the PII gateway for the cloud fallback.
 * - [memoryStore]: the Phase 2.1 three-tier memory + macros (same Room DB).
 *
 * The AgentRunner itself is built in the ViewModel, because it needs the
 * ViewModel's navigation and model-reply callbacks.
 */
class MusaApplication : Application() {

    val llmRepository: LlmEngineRepository by lazy { LlmEngineRepository(this) }

    val agentLedger: AgentLedger by lazy { AgentLedger(this) }

    val piiRedactor: PiiRedactor by lazy { PiiRedactor() }

    val memoryStore: MemoryStore by lazy { MemoryStore(agentLedger) }

    /** Phase 3.0 — in-app performance metrics (same Room ledger). */
    val metricsStore: MetricsStore by lazy { MetricsStore(agentLedger) }

    /** Fix 1 — durable conversation history (chat_messages table, same Room DB). */
    val chatHistoryStore: ChatHistoryStore by lazy { ChatHistoryStore(agentLedger) }
}
