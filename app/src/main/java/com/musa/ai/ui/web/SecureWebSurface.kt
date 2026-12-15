package com.musa.ai.ui.web

import com.musa.ai.runtime.SignedWebMessageCodec
import com.musa.ai.runtime.WebBridgeMessageType

import android.annotation.SuppressLint
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.musa.ai.ui.components.BlueprintGradientButton
import com.musa.ai.ui.theme.MusaColors
import org.json.JSONObject

/**
 * سطح WebView آمن حقيقي:
 * - قائمة أصول HTTPS مسموحة فقط (تحجب file:// وjavascript: وhttp:// الخارجي).
 * - صفر واجهة JS عشوائية؛ تواصل حصري عبر WebMessagePort موقّع بـ HMAC-SHA256.
 * - يحفظ كائن WebView وحالة الصفحة عند التبديل، بينما تبقى شجرة المحادثة الأصلية محفوظة دون فقد.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SecureWebSurface(
    initialUrl: String,
    trustedHostOrigin: String?,
    codec: SignedWebMessageCodec,
    liveStateJson: JSONObject,
    onSwitchBackToNative: () -> Unit,
    onSummarizeUrlInChat: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var draftUrl by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    var activeUrl by rememberSaveable(initialUrl) { mutableStateOf(initialUrl) }
    var blockedReasonAr by remember { mutableStateOf<String?>(null) }
    var activePort by remember { mutableStateOf<WebMessagePort?>(null) }

    val webView = remember {
        WebView(context).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.allowFileAccess = false
            settings.allowContentAccess = false
            @Suppress("DEPRECATION")
            settings.allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            settings.allowUniversalAccessFromFileURLs = false
            settings.mixedContentMode = android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.setGeolocationEnabled(false)
            settings.builtInZoomControls = true
            settings.displayZoomControls = false
            CookieManager.getInstance().setAcceptThirdPartyCookies(this, false)
        }
    }

    DisposableEffect(webView) {
        onDispose {
            runCatching { activePort?.close() }
            runCatching { webView.stopLoading() }
            runCatching { webView.destroy() }
        }
    }

    fun attachSignedChannel(view: WebView, loadedUrl: String?) {
        val origin = SignedWebMessageCodec.canonicalOrigin(loadedUrl, codec.debugLocalhostAllowed()) ?: return
        if (!codec.isOriginAllowed(loadedUrl, trustedHostOrigin)) return
        runCatching { activePort?.close() }
        val channel = view.createWebMessageChannel()
        val nativePort = channel[0]
        val webPort = channel[1]
        nativePort.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
            override fun onMessage(port: WebMessagePort?, message: WebMessage?) {
                val raw = message?.data ?: return
                codec.verifyInbound(raw).onSuccess { env ->
                    when (env.type) {
                        WebBridgeMessageType.SWITCH_TO_NATIVE_CHAT -> onSwitchBackToNative()
                        WebBridgeMessageType.PING -> {
                            port?.postMessage(WebMessage(codec.signOutbound(WebBridgeMessageType.PONG, JSONObject())))
                        }
                        else -> Unit
                    }
                }
            }
        })
        activePort = nativePort
        val initEnvelope = codec.signOutbound(WebBridgeMessageType.STATE_SYNC, liveStateJson)
        view.postWebMessage(WebMessage(initEnvelope, arrayOf(webPort)), Uri.parse(origin))
    }

    LaunchedEffect(liveStateJson, activePort) {
        val port = activePort ?: return@LaunchedEffect
        if (codec.isOriginAllowed(webView.url, trustedHostOrigin)) {
            runCatching { port.postMessage(WebMessage(codec.signOutbound(WebBridgeMessageType.STATE_SYNC, liveStateJson))) }
        }
    }

    Column(modifier = modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = draftUrl,
                onValueChange = { draftUrl = it },
                singleLine = true,
                label = { Text("رابط HTTPS مسموح") },
                modifier = Modifier.weight(1f)
            )
            // Adaptation: MusaLiquidPrimaryButton does not exist; real
            // BlueprintGradientButton (ui/components/BlueprintGlass.kt).
            BlueprintGradientButton(
                onClick = {
                    val normalized = draftUrl.trim().let { if (it.startsWith("http")) it else "https://$it" }
                    if (codec.isOriginAllowed(normalized, trustedHostOrigin)) {
                        blockedReasonAr = null
                        activeUrl = normalized
                        webView.loadUrl(normalized)
                    } else {
                        blockedReasonAr = "محجوب أمنيًا: النطاق غير مدرج في قائمة الأصول المسموحة (HTTPS Allowlist)."
                    }
                }
            ) { Text("فتح") }
            BlueprintGradientButton(onClick = { onSummarizeUrlInChat(activeUrl) }) { Text("لخّص") }
        }

        blockedReasonAr?.let { err ->
            Text(text = err, style = MaterialTheme.typography.labelSmall, color = MusaColors.Error)
        }

        AndroidView(
            modifier = Modifier.fillMaxSize().clip(RoundedCornerShape(16.dp)),
            factory = {
                webView.apply {
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val target = request?.url?.toString()
                            val allowed = codec.isOriginAllowed(target, trustedHostOrigin)
                            if (!allowed) {
                                blockedReasonAr = "تم حجب التنقل لنطاق غير مسموح: ${request?.url?.host ?: "غير معروف"}"
                            }
                            return !allowed
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (view != null) attachSignedChannel(view, url)
                        }
                    }
                    if (codec.isOriginAllowed(activeUrl, trustedHostOrigin)) {
                        loadUrl(activeUrl)
                    } else {
                        blockedReasonAr = "أدخل رابط مضيف موثوق (HTTPS) أو فعّل مضيفًا بعيدًا لفتح سطح الويب."
                    }
                }
            }
        )
    }
}