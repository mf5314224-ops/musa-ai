package com.musa.ai

import androidx.compose.foundation.background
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
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * First-run screen: no model is on the device yet. The user picks one
 * model and downloads it once (Wi-Fi recommended). No terminal, no VPN,
 * no manual setup — just one tap.
 */
@Composable
fun DownloadScreen(
    models: List<ModelInfo>,
    downloadState: DownloadState,
    downloadingModelId: String?,
    onDownload: (ModelInfo) -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp)
    ) {
        Text(
            text = "أهلاً بيك في موسى AI",
            fontSize = 24.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "مساعد ذكي يعمل بالكامل على هاتفك — بدون إنترنت، بدون حساب، وبدون اشتراك.\n\nاختر نموذجاً وحمّله مرة واحدة، وبعدها يشتغل كل شيء على الجهاز نفسه.",
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(20.dp))
        Text(
            text = "اختر النموذج:",
            fontSize = 18.sp,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurface
        )
        Spacer(modifier = Modifier.height(12.dp))
        for (model in models) {
            ModelCard(
                model = model,
                isDownloading = downloadingModelId == model.id,
                downloadState = if (downloadingModelId == model.id) downloadState else DownloadState.Idle,
                onDownload = { onDownload(model) }
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
        if (downloadState is DownloadState.Error) {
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
            text = "نصيحة: حمّل النموذج على الواي فاي. النموذج الافتراضي حجمه 328 ميجا فقط.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun ModelCard(
    model: ModelInfo,
    isDownloading: Boolean,
    downloadState: DownloadState,
    onDownload: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = model.displayName,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = "${model.sizeLabel} • ${model.speedNote}",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (isDownloading) {
                    CircularProgressIndicator()
                } else {
                    Button(onClick = onDownload) {
                        Text("تحميل")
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
                Text(
                    text = "${downloadState.downloadedBytes / 1024 / 1024} / ${downloadState.totalBytes / 1024 / 1024} ميجا",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
