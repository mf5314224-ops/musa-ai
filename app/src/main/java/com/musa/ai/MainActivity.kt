package com.musa.ai

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.viewmodel.compose.viewModel

val MusaBackground = Color(0xFFF4F6F9)
val MusaCard = Color(0xFFFFFFFF)
val MusaPrimary = Color(0xFF1E293B)
val MusaAccent = Color(0xFF0E7490)
val MusaOnDeviceGreen = Color(0xFF15803D)
val MusaUserBubble = Color(0xFF0E7490)
val MusaModelBubble = Color(0xFFFFFFFF)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MusaApp()
        }
    }
}

@Composable
fun MusaApp() {
    val vm: ChatViewModel = viewModel()
    val ui by vm.ui.collectAsState()
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(
            colorScheme = lightColorScheme(
                background = MusaBackground,
                surface = MusaCard,
                primary = MusaPrimary,
                secondary = MusaAccent
            )
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                when {
                    ui.showSettings -> SettingsScreen(
                        state = ui,
                        onBack = { vm.toggleSettings(false) },
                        onSelectModel = { vm.selectModel(it) },
                        onDownloadModel = { vm.downloadModel(it) },
                        onDeleteModel = { vm.deleteModel(it) },
                        onBackendChange = { vm.setBackend(it) },
                        onThinkingChange = { vm.setThinking(it) },
                        onCloudChange = { enabled, key -> vm.setCloud(enabled, key) },
                        onHfTokenChange = { vm.setHfToken(it) }
                    )
                    ui.downloadedIds.isEmpty() && !ui.cloudEnabled -> DownloadScreen(
                        models = ModelCatalog.ALL,
                        downloadState = ui.downloadState,
                        downloadingModelId = ui.downloadingModelId,
                        onDownload = { vm.downloadModel(it) },
                        onOpenSettings = { vm.toggleSettings(true) }
                    )
                    else -> ChatScreen(
                        state = ui,
                        onInputChange = { vm.setInput(it) },
                        onSend = { vm.send() },
                        onNewChat = { vm.newChat() },
                        onOpenSettings = { vm.toggleSettings(true) }
                    )
                }
            }
        }
    }
}
