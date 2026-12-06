package com.musa.ai

import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tools the on-device model can call by itself (LiteRT-LM automatic tool
 * calling). This is what makes the app an agent, not just a chatbot:
 * the model decides when a calculation or the current time is needed,
 * calls the tool, and uses the result in its answer.
 */
class MusaTools : ToolSet {

    companion object {
        /**
         * Fix C (re-audit, 2026-12-06) — tool-call counter: how many times
         * the library actually executed one of these functions. The
         * library consumes `tool_calls` chunks internally (handleToolCalls)
         * and never surfaces them to the app's flow, so counting the
         * executions HERE is the only way to see the automatic tool-call
         * loop. Process-wide (companion) because the library creates a
         * fresh MusaTools instance per Conversation; reset at the start of
         * each generation in LlmEngine.generateStreaming, read at its end.
         * Atomic: the library invokes tools off the caller's thread.
         */
        private val toolCallCounter = AtomicInteger(0)

        /** Total tool executions since the last [resetToolCallCount]. */
        val toolCallCount: Int get() = toolCallCounter.get()

        /** Zero the counter — called at the start of each generation. */
        fun resetToolCallCount() {
            toolCallCounter.set(0)
        }

        private fun noteToolCall() {
            toolCallCounter.incrementAndGet()
        }
    }

    @Tool(description = "احسب عملية حسابية بين رقمين: جمع أو طرح أو ضرب أو قسمة")
    fun calculate(
        @ToolParam(description = "الرقم الأول") a: Double,
        @ToolParam(description = "العملية الحسابية: + أو - أو * أو /") op: String,
        @ToolParam(description = "الرقم الثاني") b: Double
    ): Double {
        noteToolCall()
        return when (op.trim()) {
            "+" -> a + b
            "-" -> a - b
            "*" -> a * b
            "/" -> if (b == 0.0) Double.NaN else a / b
            else -> Double.NaN
        }
    }

    @Tool(description = "احسب النسبة المئوية: كم يساوي عدد معين بالمئة من قيمة كلية")
    fun percentage(
        @ToolParam(description = "النسبة المئوية، مثال: 15 تعني 15 بالمئة") percent: Double,
        @ToolParam(description = "القيمة الكلية") value: Double
    ): Double {
        noteToolCall()
        return value * percent / 100.0
    }

    @Tool(description = "اعرف التاريخ والوقت الحالي على الهاتف")
    fun now(): String {
        noteToolCall()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return fmt.format(Date())
    }
}
