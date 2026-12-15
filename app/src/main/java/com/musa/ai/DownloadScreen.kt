package com.musa.ai

import com.musa.ai.ui.components.BlueprintGlassCard
import com.musa.ai.ui.components.BlueprintGradientButton
import com.musa.ai.ui.components.blueprintGrid
import com.musa.ai.ui.components.BlueprintGlowOrb

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * First-run screen: the user picks HOW to use Musa before any model is
 * on the device. C-047 (Round 7, final): Cloud Gemini and the local
 * model are two equally clear choices at the TOP of the screen — the
 * beginner must not scroll past a 347 MB download list before learning
 * there is a no-download way in. The on-device model is optional, not
 * the gate to the whole app.
 */
@Composable
fun DownloadScreen(
    models: List<ModelInfo>,
    downloadedIds: Set<String>,
    downloadState: DownloadState,
    downloadingModelId: String?,
    resumedBytes: Map<String, Long>,
    onDownload: (ModelInfo) -> Unit,
    onCancelDownload: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize().blueprintGrid()
            .verticalScroll(rememberScrollState())
            .padding(14.dp)
    ) {
        // Blueprint onboarding: glow orb hero.
        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            BlueprintGlowOrb()
        }
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = "أهلاً بيك في موسى AI",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "مرحباً بك في Musa AI. اختر طريقة استخدام موسى:\n\n1. Gemini السحابي — ابدأ المحادثة بدون تحميل نموذج. تحتاج اتصال بالإنترنت ومفتاح Gemini API.\n\n2. نموذج محلي على هاتفك — حمّل النموذج مرة واحدة واستخدمه على جهازك بدون الحاجة للإنترنت أثناء التشغيل.\n\nتقدر تبدأ بالسحابة، وتحمّل نموذجاً محلياً في أي وقت لاحقاً.",
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(20.dp))
        // Choice 1 — cloud, FIRST and equal to the local choice.
        CloudChoiceCard(onOpenSettings = onOpenSettings)
        Spacer(modifier = Modifier.height(20.dp))
        // Choice 2 — local model.
        Text(
            text = "استخدم نموذجاً على هاتفك",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "حمّل النموذج مرة واحدة، وبعدها تقدر تستخدمه محلياً بدون اتصال بالإنترنت.",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "حجم التحميل كبير — يُفضّل استخدام الواي فاي لتوفير باقة الموبايل. الأحجام تقريبية وقد تختلف حسب إصدار الملف.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(modifier = Modifier.height(12.dp))
        for (model in models) {
            ModelCard(
                model = model,
                downloaded = downloadedIds.contains(model.id),
                resumedBytes = resumedBytes[model.id] ?: 0L,
                isDownloading = downloadingModelId == model.id,
                // The Cancelled state carries its model id, so the card
                // still sees it after downloadingModelId is cleared.
                downloadState = when {
                    downloadingModelId == model.id -> downloadState
                    downloadState is DownloadState.Cancelled && downloadState.modelId == model.id -> downloadState
                    downloadState is DownloadState.Error && downloadState.modelId == model.id -> downloadState
                    else -> DownloadState.Idle
                },
                onDownload = { onDownload(model) },
                onCancelDownload = onCancelDownload
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
        if (downloadState is DownloadState.Error && downloadState.modelId == null) {
            Text(
                text = downloadState.message,
                fontSize = 14.sp,
                color = Color(0xFFB91C1C),
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(
            onClick = onOpenSettings,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("الإعدادات المتقدمة (توكن Hugging Face)")
        }
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = "لو التحميل وقف بسبب ضعف الإنترنت، مش لازم تبدأ من الأول. اضغط «إعادة المحاولة» وموسى هيكمل تحميل الجزء المتبقي، طالما الملف المؤقت لسه موجود. لو قفلت التطبيق أثناء التحميل، التحميل يتوقف لكن الجزء المحمّل بيتحفظ وتقدر تستكمله لما ترجع.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Choice 1 — start chatting on Cloud Gemini with no download. The free
 * limits wording is deliberately hedged: free availability is subject
 * to the provider's current terms, never promised as unconditional.
 */
@Composable
private fun CloudChoiceCard(onOpenSettings: () -> Unit) {
    BlueprintGlassCard(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = "ابدأ المحادثة بدون تحميل — الأسرع للبدء",
            fontSize = 17.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = "استخدم Gemini السحابي بمفتاح API. يحتاج اتصال بالإنترنت، وقد يستهلك بيانات حسب الاستخدام. قد تتوفر حدود استخدام مجانية، وقد تختلف حسب الخدمة وإعدادات حسابك.",
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(10.dp))
        BlueprintGradientButton(
            onClick = onOpenSettings,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("تفعيل Gemini والبدء")
        }
    
    }
}

@Composable
fun ModelCard(
    model: ModelInfo,
    downloaded: Boolean,
    resumedBytes: Long,
    isDownloading: Boolean,
    downloadState: DownloadState,
    onDownload: () -> Unit,
    onCancelDownload: () -> Unit
) {
    BlueprintGlassCard(modifier = Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = model.displayName,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${model.sizeLabel} (تقريبي) • ${model.speedNote}",
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (downloaded) {
                    Text(
                        text = "محمّل على الجهاز ✓",
                        fontSize = 13.sp,
                        color = MusaOnDeviceGreen
                    )
                }
            }
            if (isDownloading) {
                CircularProgressIndicator()
            } else if (!downloaded) {
                // Gemini emulator fix: exact tags download-<id> /
                // resume-<id> (visible as resource-id via
                // testTagsAsResourceId at the root). 48dp minimum is
                // enforced inside BlueprintGradientButton.
                val resuming = resumedBytes > 0 ||
                    downloadState is DownloadState.Cancelled
                BlueprintGradientButton(
                    onClick = onDownload,
                    testTag = (if (resuming) "resume-" else "download-") + model.id,
                    modifier = Modifier.semantics {
                        contentDescription = (if (resuming) "resume-" else "download-") + model.id
                    }
                ) {
                    // Resume shows what it is: the kept part is not
                    // downloaded again, only the remainder.
                    Text(if (resuming) "استكمال التحميل" else "تحميل")
                }
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Text(text = model.description, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
        if (model.requiresToken) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "يحتاج توكن Hugging Face مجاني (اقبل رخصة Gemma أولاً). ضع التوكن من الإعدادات.",
                fontSize = 13.sp,
                color = Color(0xFF92400E)
            )
        }
        if (!downloaded && resumedBytes > 0 && !isDownloading) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "تم الاحتفاظ بـ ${resumedBytes / 1024 / 1024} ميجا من أصل ${model.sizeLabel} تقريباً — سيتم تحميل الجزء المتبقي فقط.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (isDownloading && downloadState is DownloadState.Downloading) {
            Spacer(modifier = Modifier.height(10.dp))
            val progress = if (downloadState.totalBytes > 0) {
                downloadState.downloadedBytes.toFloat() / downloadState.totalBytes.toFloat()
            } else 0f
            LinearProgressIndicator(
                progress = { progress },
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = "${downloadState.downloadedBytes / 1024 / 1024} / ${downloadState.totalBytes / 1024 / 1024} ميجا",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                // Cancel keeps the .part (pause-like): the user can
                // resume later. It is NOT delete (delete lives in
                // Settings and removes file + .part + verified size).
                // Labelled "إيقاف مؤقت", not "إلغاء": cancelling
                // keeps the kept part; only حذف removes anything.
                TextButton(
                    onClick = onCancelDownload,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("pause-" + model.id)
                        .semantics { contentDescription = "pause-" + model.id }
                ) {
                    Text("إيقاف مؤقت")
                }
            }
        }
        if (downloadState is DownloadState.Error && !isDownloading) {
            // Gemini: persistent error on the card itself
            // (download-error-<id>), never a transient Snackbar.
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = downloadState.message,
                fontSize = 13.sp,
                color = Color(0xFFB91C1C),
                modifier = Modifier.testTag("download-error-" + model.id)
            )
        }
        if (downloadState is DownloadState.Cancelled && !isDownloading) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "تم إيقاف التحميل مؤقتاً — تم الاحتفاظ بـ ${downloadState.downloadedBytes / 1024 / 1024} / ${downloadState.totalBytes / 1024 / 1024} ميجا. اضغط «استكمال التحميل» للمتابعة.",
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    
    }
}
