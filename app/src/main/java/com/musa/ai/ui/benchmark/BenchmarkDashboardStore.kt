package com.musa.ai.ui.benchmark

import com.musa.ai.core.telemetry.FairBenchmarkLogger
import com.musa.ai.core.telemetry.FairBenchmarkReportBuilder
import com.musa.ai.data.files.ArabicNormalizer
import com.musa.ai.runtime.SignedWebMessageCodec
import com.musa.ai.runtime.WebBridgeMessageType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant

data class BenchmarkDashboardUiModel(
    val dashboardState: BenchmarkDashboardState? = null,
    val rawJson: String? = null,
    val sourceLabelAr: String = "لا يوجد تقرير محمّل بعد",
    val errorMessageAr: String? = null,
    val isRunningSelfCheck: Boolean = false
)

class BenchmarkDashboardStore(
    private val defaultReportsDir: File? = null
) {
    private val _uiState = MutableStateFlow(BenchmarkDashboardUiModel())
    val uiState: StateFlow<BenchmarkDashboardUiModel> = _uiState.asStateFlow()

    fun loadLatestFromDefaultDirectory(): Boolean {
        val dir = defaultReportsDir ?: return false
        return loadLatestFromDirectory(dir)
    }

    fun loadLatestFromDirectory(dir: File): Boolean {
        if (!dir.exists() || !dir.isDirectory) return false
        val latest = dir.listFiles { file ->
            file.isFile && file.name.startsWith("fair_benchmark_") && file.name.endsWith(".json")
        }?.maxByOrNull { it.lastModified() } ?: return false

        return importFromJsonString(
            rawJson = latest.readText(Charsets.UTF_8),
            sourceLabelAr = "ملف محلي: ${latest.name}"
        )
    }

    fun importFromInputStream(
        inputStream: InputStream,
        sourceLabelAr: String = "ملف JSON مستورَد"
    ): Boolean {
        return runCatching {
            val buffer = ByteArrayOutputStream()
            val chunk = ByteArray(8192)
            var total = 0
            while (true) {
                val read = inputStream.read(chunk)
                if (read <= 0) break
                total += read
                require(total <= MAX_IMPORT_BYTES) {
                    "حجم ملف التقرير يتجاوز الحد الآمن (2MB)."
                }
                buffer.write(chunk, 0, read)
            }
            buffer.toString(Charsets.UTF_8.name())
        }.fold(
            onSuccess = { raw -> importFromJsonString(raw, sourceLabelAr) },
            onFailure = { err ->
                _uiState.update {
                    it.copy(errorMessageAr = err.message ?: "تعذّرت قراءة ملف التقرير.")
                }
                false
            }
        )
    }

    fun importFromJsonString(rawJson: String, sourceLabelAr: String): Boolean {
        val parsed = BenchmarkReportUiParser.parseV2Json(rawJson)
        return parsed.fold(
            onSuccess = { state ->
                _uiState.value = BenchmarkDashboardUiModel(
                    dashboardState = state,
                    rawJson = rawJson,
                    sourceLabelAr = sourceLabelAr,
                    errorMessageAr = null,
                    isRunningSelfCheck = false
                )
                true
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        errorMessageAr = err.message ?: "ملف JSON غير مطابق لمخطط musa.fair_benchmark.v2."
                    )
                }
                false
            }
        )
    }

    /**
     * يشغّل قياسًا ذاتيًا محليًا حقيقيًا لمسارات موسى AI فقط (لا يختلق أرقام MIKA أو DSH-GO).
     */
    fun runLocalSelfBenchmark(
        deviceLabel: String,
        androidVersion: String,
        logger: FairBenchmarkLogger = FairBenchmarkLogger(enabled = true, sink = { _, _ -> }),
        iterations: Int = 5
    ): String {
        _uiState.update { it.copy(isRunningSelfCheck = true, errorMessageAr = null) }

        val codec = SignedWebMessageCodec()
        repeat(iterations.coerceIn(1, 25)) { i ->
            val taskId = "self-$i"
            logger.markPromptDispatched(taskId)
            ArabicNormalizer.normalizeForMatch("فحص محلي فوري لموسى AI رقم $i")
            logger.markFirstResponseRendered(taskId, source = "local_self_check")

            logger.markToolStart(taskId, "signed_bridge_roundtrip")
            val signed = codec.signOutbound(WebBridgeMessageType.PING, JSONObject().put("i", i))
            val ok = codec.verifyInbound(signed).isSuccess
            logger.markToolEnd(taskId, "signed_bridge_roundtrip", verified = ok)
        }

        val musaMetrics = logger.snapshotAsAppMetrics(
            packageName = "com.musa.ai",
            displayName = "Musa AI (قياس ذاتي محلي)"
        )
        val reportJson = FairBenchmarkReportBuilder.buildJsonReport(
            deviceLabel = deviceLabel,
            androidVersion = androidVersion,
            runsPerTask = iterations,
            taskIds = listOf("first_response_ping", "signed_bridge_roundtrip"),
            apps = listOf(musaMetrics),
            generatedAtIso = Instant.now().toString()
        ).toString(2)

        importFromJsonString(reportJson, sourceLabelAr = "فحص محلي مباشر لموسى AI")
        return reportJson
    }

    fun exportCurrentJson(outputStream: OutputStream): Boolean {
        val content = _uiState.value.rawJson ?: return false
        return runCatching {
            outputStream.write(content.toByteArray(Charsets.UTF_8))
            outputStream.flush()
            true
        }.getOrElse { err ->
            _uiState.update { it.copy(errorMessageAr = "تعذّر التصدير: ${err.message}") }
            false
        }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessageAr = null) }
    }

    companion object {
        private const val MAX_IMPORT_BYTES = 2 * 1024 * 1024
    }
}