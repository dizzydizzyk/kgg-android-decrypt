package com.dizzydizzyk.kggdecrypt.ui.screens

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dizzydizzyk.kggdecrypt.core.ExtractedWebSession
import com.dizzydizzyk.kggdecrypt.core.KugooCookieParser
import kotlinx.coroutines.delay

private const val KUGOU_WEB_URL = "https://www.kugou.com/"
private const val DESKTOP_USER_AGENT =
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

private val COOKIE_PROBE_URLS = listOf(
    "https://www.kugou.com/",
    "https://kugou.com/",
    "https://m.kugou.com/",
    "https://login.user.kugou.com/",
)

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebLoginDialog(
    onDismiss: () -> Unit,
    onSessionCaptured: (ExtractedWebSession) -> Unit,
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var detectedSession by remember { mutableStateOf<ExtractedWebSession?>(null) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }

    fun probeCookies(manual: Boolean = false) {
        val cookieManager = CookieManager.getInstance()
        cookieManager.flush()
        val urls = buildList {
            webViewRef?.url?.takeIf { it.startsWith("http") }?.let(::add)
            addAll(COOKIE_PROBE_URLS)
        }.distinct()

        for (url in urls) {
            val rawCookie = cookieManager.getCookie(url)
            val parsed = KugooCookieParser.parseCookieHeader(rawCookie)
            if (parsed != null) {
                detectedSession = parsed
                feedbackMessage = null
                return
            }
        }
        if (manual) {
            feedbackMessage = "未在 Cookie 中找到 KugooID 和 t，请先完成酷狗网页登录"
        }
    }

    // Periodically check cookies so AJAX / QR login is detected without requiring a page reload.
    LaunchedEffect(Unit) {
        while (true) {
            delay(1500)
            probeCookies(manual = false)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, contentDescription = "关闭")
                        }
                    },
                    title = {
                        Text(
                            text = "登录酷狗网页版",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    actions = {
                        IconButton(onClick = { webViewRef?.reload() }) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "刷新")
                        }
                        IconButton(
                            onClick = {
                                val cookieManager = CookieManager.getInstance()
                                detectedSession = null
                                feedbackMessage = "已清除 Cookie，可重新登录"
                                cookieManager.removeAllCookies {
                                    cookieManager.flush()
                                    webViewRef?.post {
                                        webViewRef?.loadUrl(KUGOU_WEB_URL)
                                    }
                                }
                            },
                        ) {
                            Icon(Icons.Rounded.DeleteSweep, contentDescription = "清除 Cookie")
                        }
                        IconButton(
                            onClick = {
                                probeCookies(manual = true)
                                detectedSession?.let(onSessionCaptured)
                            },
                        ) {
                            Icon(Icons.Rounded.Check, contentDescription = "提取并保存")
                        }
                    },
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                val session = detectedSession
                if (session != null) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "已检测到登录 Cookie",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                                Text(
                                    text = "KugooID: ${session.accountId} · t: ${session.authToken.take(10)}…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Button(onClick = { onSessionCaptured(session) }) {
                                Text("保存")
                            }
                        }
                    }
                } else {
                    Surface(
                        color = if (feedbackMessage != null) {
                            MaterialTheme.colorScheme.errorContainer
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerHigh
                        },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = feedbackMessage ?: "请在下方网页登录酷狗账号，登录成功后将自动提取 KugooID 与 t。",
                            style = MaterialTheme.typography.bodySmall,
                            color = if (feedbackMessage != null) {
                                MaterialTheme.colorScheme.onErrorContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        )
                    }
                }

                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    factory = { context ->
                        WebView(context).apply {
                            val cookieManager = CookieManager.getInstance()
                            cookieManager.setAcceptCookie(true)
                            cookieManager.setAcceptThirdPartyCookies(this, true)

                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = true
                                useWideViewPort = true
                                loadWithOverviewMode = true
                                builtInZoomControls = true
                                displayZoomControls = false
                                mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                userAgentString = DESKTOP_USER_AGENT
                            }

                            webChromeClient = object : WebChromeClient() {
                                override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                    loadProgress = newProgress
                                }
                            }

                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                ): Boolean {
                                    val scheme = request?.url?.scheme?.lowercase()
                                    return scheme != "http" && scheme != "https"
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    super.onPageFinished(view, url)
                                    probeCookies(manual = false)
                                }
                            }

                            webViewRef = this
                            loadUrl(KUGOU_WEB_URL, mapOf("User-Agent" to DESKTOP_USER_AGENT))
                        }
                    },
                )
            }
        }
    }
}
