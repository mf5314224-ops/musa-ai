package com.musa.ai

import androidx.compose.foundation.BorderStroke
import com.musa.ai.ui.components.BlueprintGlassCard
import com.musa.ai.ui.components.BlueprintGradientButton
import com.musa.ai.ui.components.blueprintGrid
import com.musa.ai.ui.components.BlueprintGlowOrb

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Send
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.testTag
import android.content.Intent
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.musa.ai.ui.components.MusaCompanionStatusDock
import com.musa.ai.ui.components.ResponseContractParser
import com.musa.ai.ui.components.StructuredResponseContractCard
import com.musa.ai.ui.components.MusaOrbState
import com.musa.ai.ui.components.MusaTestTags
import com.musa.ai.ui.theme.MusaColors
import org.json.JSONObject
import com.musa.ai.runtime.SignedWebMessageCodec
import com.musa.ai.ui.web.SecureWebSurface

@Composable
fun ChatScreen(
    state: ChatUiState,
    onInputChange: (String) -> Unit,
    onSend: () -> Unit,
    onNewChat: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenMemory: () -> Unit = {},
    onOpenVoice: () -> Unit = {},
    onOpenDashboard: () -> Unit = {},
    onCorrect: (Long, String) -> Unit = { _, _ -> },
    // Gemini gap-closure f7 (keep-list-composed): all optional with
    // defaults, so existing callers/screenshots are unchanged. Parent
    // wires these from the remote-host state when enabling web mode.
    // Adaptations vs Gemini snippet: no haze dep (hazeSource dropped),
    // no ChatMessageList/uiState.isWebViewMode/container/viewModel
    // members in the real code — the inline LazyColumn below IS the
    // kept list, and callbacks are plain lambdas.
    isWebViewMode: Boolean = false,
    browserUrl: String = "",
    trustedHostOrigin: String? = null,
    signedWebCodec: SignedWebMessageCodec? = null,
    liveStateJson: JSONObject = JSONObject(),
    onToggleWebViewMode: (Boolean) -> Unit = {},
    onSummarizeUrlInChat: (String) -> Unit = {},
    // Gemini Batch2 orb: optional, defaults keep existing callers intact.
    // Caller wires orbAudioLevel from the voice pipeline and
    // orbReducedMotion from the user setting when available; dock tap
    // defaults to the real voice entry (onOpenVoice), never a dead click.
    orbAudioLevel: Float = 0f,
    orbReducedMotion: Boolean = false,
    onOrbClick: (() -> Unit)? = null
) {
    val listState = rememberLazyListState()
    val exportContext = LocalContext.current
    var pendingExport by remember { mutableStateOf("") }
    val exportSaveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null && pendingExport.isNotEmpty()) ExportSave.write(exportContext.contentResolver, uri, pendingExport)
    }
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) {
            listState.animateScrollToItem(state.messages.size - 1)
        }
    }
    // f7: chat tree (listState, draft input, streaming) stays composed
    // while the web surface overlays it — nothing is disposed on toggle.
    Box(modifier = Modifier.fillMaxSize()) {
    Column(modifier = Modifier.fillMaxSize().blueprintGrid()) {
        // Top bar: app name + on-device / cloud badge + actions.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MusaCard)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "موسى AI",
                    fontSize = 17.sp, maxLines = 1,
                    fontWeight = FontWeight.Bold,
                    color = MusaPrimary
                )
                Text(
                    text = if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
                        "سحابي — Gemini"
                    } else {
                        "على الجهاز — ${state.selectedModel.displayName}"
                    },
                    fontSize = 11.sp, maxLines = 1,
                    color = if (state.cloudEnabled && state.geminiKey.isNotBlank()) {
                        MusaAccent
                    } else {
                        MusaOnDeviceGreen
                    }
                )
            }
            // On-device / cloud indicator dot.
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(
                        if (state.cloudEnabled && state.geminiKey.isNotBlank()) MusaAccent
                        else MusaOnDeviceGreen
                    )
            )
            Spacer(modifier = Modifier.width(12.dp))
            if (state.messages.isNotEmpty()) {
                TextButton(onClick = {
                    val md = ExportShare.markdown(state.messages.map {
                        (if (it.role == Role.USER) "أنت" else "موسى") to it.text
                    })
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, "محادثة موسى AI")
                        putExtra(Intent.EXTRA_TEXT, md)
                    }
                    pendingExport = md; exportSaveLauncher.launch(ExportSave.fileName("md", System.currentTimeMillis()))
                }) { Text(text = "تصدير", fontSize = 12.sp, color = MusaAccent, maxLines = 1) }
            }
            TextButton(onClick = onOpenMemory, modifier = Modifier.testTag(MusaTestTags.CHAT_MEMORY)) {
                Text(text = "الذاكرة", fontSize = 12.sp, color = MusaAccent, maxLines = 1)
            }
            // Phase 3.0 — voice entry point + proof dashboard entry.
            TextButton(onClick = onOpenDashboard, modifier = Modifier.testTag(MusaTestTags.CHAT_DASHBOARD)) {
                Text(text = "لوحة الإثبات", fontSize = 12.sp, color = MusaAccent, maxLines = 1)
            }
            IconButton(onClick = onOpenVoice, modifier = Modifier.size(48.dp).testTag(MusaTestTags.CHAT_VOICE)) {
                Icon(Icons.Filled.Mic, contentDescription = "المحادثة الصوتية")
            }
            IconButton(onClick = onNewChat, modifier = Modifier.size(48.dp).testTag(MusaTestTags.CHAT_NEW)) {
                Icon(Icons.Filled.Add, contentDescription = "محادثة جديدة")
            }
            IconButton(onClick = onOpenSettings, modifier = Modifier.size(48.dp).testTag(MusaTestTags.CHAT_SETTINGS)) {
                Icon(Icons.Filled.Settings, contentDescription = "الإعدادات")
            }
        }

        // Gemini Batch2: 5-state orb status dock (48dp+ touch, TalkBack
        // stateDescription inside). LISTENING follows the real voice flag,
        // THINKING generation, EXECUTING agents/benchmark, ERROR engine.
        val orbState = when {
            state.engineError != null -> MusaOrbState.ERROR
            state.showVoice -> MusaOrbState.LISTENING
            state.showAgents || state.benchmarkRunning -> MusaOrbState.EXECUTING
            state.isGenerating -> MusaOrbState.THINKING
            else -> MusaOrbState.IDLE
        }
        MusaCompanionStatusDock(
            state = orbState,
            subtitleAr = when (orbState) {
                MusaOrbState.LISTENING -> "اضغط للتحدث مع موسى"
                MusaOrbState.THINKING -> "جارٍ توليد الرد"
                MusaOrbState.EXECUTING -> "الوكلاء يعملون الآن"
                MusaOrbState.ERROR -> state.engineError ?: "حدث خطأ"
                MusaOrbState.IDLE -> "اضغط لبدء محادثة صوتية"
            },
            audioLevel = orbAudioLevel,
            onClick = onOrbClick ?: onOpenVoice,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
            reducedMotion = orbReducedMotion
        )

        // Messages.
        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (state.messages.isEmpty()) {
                item {
                    Spacer(modifier = Modifier.height(24.dp))
                    Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        BlueprintGlowOrb()
                    }
                    Spacer(modifier = Modifier.height(16.dp))
                    BlueprintGlassCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "أهلاً! أنا موسى، مساعدك الذكي — أعمل على هاتفك نفسه، بدون إنترنت.\n\nاسألني أي سؤال، أو جرّب: «احسب 15% من 850» أو «الساعة كام دلوقتي؟»",
                        fontSize = 16.sp,
                        color = MusaPrimary,
                        modifier = Modifier.padding(16.dp)
                    )
                    }
                }
            }
            items(state.messages) { message ->
                MessageBubble(message, onCorrect = onCorrect)
            }
            if (state.isGenerating && state.messages.lastOrNull()?.isStreaming != true) {
                item {
                    Row(
                        modifier = Modifier.padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = "موسى بيكتب…", fontSize = 14.sp, color = Color.Gray)
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(8.dp)) }
        }

        // Input row.
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(MusaCard)
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedTextField(
                value = state.input,
                onValueChange = onInputChange,
                placeholder = { Text("اكتب رسالتك…") },
                modifier = Modifier.weight(1f),
                singleLine = false,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = { onSend() })
            )
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
                onClick = onSend,
                enabled = !state.isGenerating && state.input.isNotBlank(),
                modifier = Modifier
                    .testTag(MusaTestTags.CHAT_SEND)
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(MusaAccent)
            ) {
                Icon(
                    Icons.Filled.Send,
                    contentDescription = "إرسال",
                    tint = Color.White
                )
            }
        }
    }
    if (isWebViewMode) {
        val codec = signedWebCodec
        if (codec != null) {
            // Batch1 f8 (block 52), adapted: with a trusted remote host and
            // no explicit page (blank / default google.com), open the host's
            // /ui surface. The chat Column above stays composed either way
            // (listState, draft, streaming preserved) — minimal patch only;
            // no haze/container/viewModel members exist in the real screen.
            val webStartUrl = remember(browserUrl, trustedHostOrigin) {
                val origin = trustedHostOrigin?.trim()?.trimEnd('/')
                if (!origin.isNullOrBlank() &&
                    (browserUrl.isBlank() || browserUrl.contains("google.com"))
                ) {
                    "$origin/ui"
                } else {
                    browserUrl
                }
            }
            SecureWebSurface(
                initialUrl = webStartUrl,
                trustedHostOrigin = trustedHostOrigin,
                codec = codec,
                liveStateJson = liveStateJson,
                onSwitchBackToNative = { onToggleWebViewMode(false) },
                onSummarizeUrlInChat = { u ->
                    onToggleWebViewMode(false)
                    onSummarizeUrlInChat(u)
                },
                modifier = Modifier
                    .fillMaxSize()
                    .background(MusaColors.Obsidian)
                    .statusBarsPadding()
                    .padding(top = 74.dp, bottom = 92.dp)
            )
        } else {
            // Honest fallback, never a dead trap: web mode requested but
            // no signed codec was wired yet.
            Column(
                modifier = Modifier.fillMaxSize().background(MusaColors.Obsidian).padding(16.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "سطح الويب غير مهيأ بعد (لا قناة موقّعة).",
                    color = MusaColors.TextPrimaryDark
                )
                Spacer(modifier = Modifier.height(12.dp))
                TextButton(onClick = { onToggleWebViewMode(false) }) {
                    Text(text = "رجوع للمحادثة", color = MusaAccent)
                }
            }
        }
    }
    }
}

@Composable
fun MessageBubble(
    message: ChatMessage,
    onCorrect: ((Long, String) -> Unit)? = null,
    // Gemini Batch3 blocks 76/77, adapted: no RichMarkdownContent /
    // cleanMarkdown / onCopyCode in the real screen — the contract is
    // parsed from the assistant message text itself, and copying falls
    // back to the real clipboard when no callback is wired.
    onCopyCode: ((String) -> Unit)? = null
) {
    val isUser = message.role == Role.USER
    val clipboard = LocalClipboardManager.current
    val parsedContract = remember(message.text, isUser) {
        if (isUser) null else ResponseContractParser.parseOrNull(message.text)
    }
    var correcting by remember { mutableStateOf(false) }
    var correctionText by remember { mutableStateOf("") }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.Start else Arrangement.End
    ) {
        Surface(
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, Color(0xFF00E5FF).copy(alpha = 0.28f)),
            color = if (isUser) MusaUserBubble else MusaModelBubble,
            shadowElevation = 1.dp,
            modifier = Modifier.fillMaxWidth(0.85f)
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                if (parsedContract != null) {
                    StructuredResponseContractCard(
                        contract = parsedContract,
                        onCopyEvidence = { evidence ->
                            if (onCopyCode != null) onCopyCode(evidence)
                            else clipboard.setText(AnnotatedString(evidence))
                        }
                    )
                } else {
                    // Existing plain-text rendering, unchanged.
                    Text(
                        text = message.text.ifBlank { "…" },
                        fontSize = 16.sp,
                        color = if (isUser) Color.White else MusaPrimary
                    )
                }
                if (!isUser && message.stats != null && !message.isStreaming) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "تم في ${"%.1f".format(message.stats.elapsedMs / 1000.0)} ثانية • " +
                            if (message.source == Source.ON_DEVICE) "على الجهاز" else "سحابي",
                        fontSize = 11.sp,
                        color = Color.Gray
                    )
                }
                if (message.isStreaming) {
                    Spacer(modifier = Modifier.height(4.dp))
                    CircularProgressIndicator(
                        modifier = Modifier.size(14.dp),
                        strokeWidth = 2.dp
                    )
                }
                // Phase 2.1 — correct a model reply: the correction becomes
                // a learned tip so the same mistake is not repeated.
                if (!isUser && !message.isStreaming && onCorrect != null) {
                    if (correcting) {
                        Spacer(modifier = Modifier.height(8.dp))
                        OutlinedTextField(
                            value = correctionText,
                            onValueChange = { correctionText = it },
                            placeholder = { Text("اكتب التصحيح…") },
                            modifier = Modifier.fillMaxWidth(),
                            maxLines = 3
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            BlueprintGradientButton(onClick = {
                                if (correctionText.isNotBlank()) {
                                    onCorrect(message.id, correctionText)
                                    correctionText = ""
                                    correcting = false
                                }
                            }) {
                                Text("حفظ التصحيح")
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            OutlinedButton(onClick = {
                                correcting = false
                                correctionText = ""
                            }) {
                                Text("إلغاء")
                            }
                        }
                    } else {
                        TextButton(onClick = { correcting = true }) {
                            Text("✎ تصحيح")
                        }
                    }
                }
            }
        }
    }
}
