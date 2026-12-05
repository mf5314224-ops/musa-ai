package com.musa.ai

import com.google.ai.edge.litertlm.Tool
import com.google.ai.edge.litertlm.ToolParam
import com.google.ai.edge.litertlm.ToolSet
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Tools the on-device model can call by itself (LiteRT-LM automatic tool
 * calling). This is what makes the app an agent, not just a chatbot:
 * the model decides when a calculation or the current time is needed,
 * calls the tool, and uses the result in its answer.
 */
class MusaTools : ToolSet {

    @Tool(description = "احسب عملية حسابية بين رقمين: جمع أو طرح أو ضرب أو قسمة")
    fun calculate(
        @ToolParam(description = "الرقم الأول") a: Double,
        @ToolParam(description = "العملية الحسابية: + أو - أو * أو /") op: String,
        @ToolParam(description = "الرقم الثاني") b: Double
    ): Double {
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
    ): Double = value * percent / 100.0

    @Tool(description = "اعرف التاريخ والوقت الحالي على الهاتف")
    fun now(): String {
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault())
        return fmt.format(Date())
    }
}
