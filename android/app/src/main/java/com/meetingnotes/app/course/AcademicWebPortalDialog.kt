package com.meetingnotes.app.course

import com.meetingnotes.app.R
import com.meetingnotes.app.ui.theme.AdaptiveShape
import com.meetingnotes.app.ui.rememberDialogWindowInsets

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val WEB_HTTPS_ONLY = "仅支持通过 HTTPS 打开学校教务网页。"
private const val WEB_LOAD_FAILED = "教务页面加载失败，请检查网络后刷新，或关闭改用截图/文件导入。"
private const val WEB_READ_FAILED = "读取课表失败，请刷新后重试，或关闭改用截图/文件导入。"

@OptIn(ExperimentalLayoutApi::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun AcademicWebPortalDialog(
    school: AcademicSchool,
    onClose: () -> Unit,
    onTable: (String, String) -> Unit,
    onUseScreenshot: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var webView by remember { mutableStateOf<WebView?>(null) }
    var host by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(true) }
    var reading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var canGoBack by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var readAttempt by remember { mutableIntStateOf(0) }
    var readJob by remember { mutableStateOf<Job?>(null) }
    var readDeadline by remember { mutableStateOf<Job?>(null) }

    fun stopRead() {
        readAttempt++
        readJob?.cancel()
        readJob = null
        readDeadline?.cancel()
        readDeadline = null
        reading = false
    }

    DisposableEffect(Unit) {
        onDispose {
            readAttempt++
            readJob?.cancel()
            readDeadline?.cancel()
        }
    }

    fun closeAndForget() {
        stopRead()
        webView?.let { view ->
            runCatching {
                view.stopLoading()
                view.clearCache(true)
                view.clearHistory()
                view.webViewClient = WebViewClient()
                view.destroy()
            }
            runCatching {
                val cookies = CookieManager.getInstance()
                cookies.removeAllCookies(null)
                cookies.flush()
                WebStorage.getInstance().deleteAllData()
            }
        }
        webView = null
        onClose()
    }

    fun openInBrowser() {
        val target = webView?.url?.takeIf { it.startsWith("https://") } ?: school.entryUrl
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            error = "无法打开系统浏览器：${e.message ?: "未知错误"}"
        }
    }

    fun readTable() {
        val view = webView ?: run {
            error = "学校页面尚未准备好，请稍后重试。"
            return
        }
        if (reading) return
        val currentPage = page
        val attempt = ++readAttempt
        error = ""
        reading = true
        fun stillHere() = view === webView && page == currentPage && attempt == readAttempt
        readDeadline = scope.launch {
            kotlinx.coroutines.delay(12_000)
            if (stillHere()) {
                stopRead()
                error = "读取课表超时，请确认页面已显示课表后重试，或关闭改用截图/文件导入。"
            }
        }
        readJob = scope.launch {
            try {
                val script = withContext(Dispatchers.IO) {
                    view.resources.openRawResource(R.raw.academic_kingosoft).bufferedReader().use { it.readText() }
                }
                val raw = withTimeout(10_000) {
                    suspendCancellableCoroutine<String?> { continuation ->
                        if (!stillHere()) {
                            continuation.resume(null)
                            return@suspendCancellableCoroutine
                        }
                        try {
                            view.evaluateJavascript(script) { result ->
                                if (continuation.isActive) continuation.resume(result)
                            }
                        } catch (e: Exception) {
                            if (continuation.isActive) continuation.resumeWithException(e)
                        }
                    }
                }
                if (!stillHere()) return@launch
                val table = withContext(Dispatchers.Default) { parseKingosoftSnapshot(raw) }
                if (!stillHere()) return@launch
                val count = table.csv.lineSequence().drop(1).count { it.isNotBlank() }
                readDeadline?.cancel()
                readDeadline = null
                reading = false
                readJob = null
                onTable(
                    table.csv,
                    (listOf("网页已识别 $count 条课程，请核对学期、周次和作息。") + table.warnings).joinToString("\n"),
                )
            } catch (_: TimeoutCancellationException) {
                if (stillHere()) {
                    stopRead()
                    error = "读取课表超时，请确认页面已显示课表后重试，或关闭改用截图/文件导入。"
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (stillHere()) {
                    stopRead()
                    error = (e as? IllegalArgumentException)?.message?.takeIf {
                        it.length <= 180 && it.any { ch -> ch in '一'..'鿿' }
                    } ?: WEB_READ_FAILED
                }
            }
        }
    }

    Dialog(
        onDismissRequest = ::closeAndForget,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val windowInsets = rememberDialogWindowInsets()
        Surface(
            modifier = Modifier.widthIn(max = 1100.dp).fillMaxWidth(0.98f).fillMaxHeight(0.96f),
            shape = AdaptiveShape(RoundedCornerShape(24.dp)),
            color = MaterialTheme.colorScheme.background,
        ) {
            Column(
                Modifier.fillMaxSize().padding(windowInsets.asPaddingValues()).padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(school.name, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(
                            host.ifBlank { "${school.system.label} · 通用网页导入" },
                            style = MaterialTheme.typography.bodySmall, maxLines = 1,
                        )
                    }
                    TextButton(onClick = ::closeAndForget) { Text("关闭") }
                }
                FlowRow(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Button(
                        enabled = !loading && !reading,
                        onClick = ::readTable,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text(if (reading) "正在读取…" else "读取当前课表") }
                    TextButton(
                        enabled = canGoBack && !loading && !reading,
                        onClick = { webView?.takeIf { it.canGoBack() }?.goBack() },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("后退") }
                    TextButton(
                        enabled = !loading && !reading,
                        onClick = {
                            error = ""
                            loading = true
                            webView?.reload()
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) { Text("刷新") }
                }
                Surface(
                    shape = AdaptiveShape(RoundedCornerShape(14.dp)),
                    modifier = Modifier.fillMaxWidth(),
                    color = if (error.isNotBlank()) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        text = when {
                            error.isNotBlank() -> error
                            reading -> "正在读取当前页面的课表…"
                            loading -> "正在加载学校页面…"
                            else -> school.guide
                        },
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        color = if (error.isNotBlank()) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (error.isNotBlank()) {
                    FlowRow(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        OutlinedButton(
                            enabled = !reading,
                            onClick = ::openInBrowser,
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text("用浏览器打开") }
                        TextButton(
                            enabled = !reading,
                            onClick = {
                                closeAndForget()
                                onUseScreenshot()
                            },
                            modifier = Modifier.heightIn(min = 44.dp),
                        ) { Text("改用截图导入") }
                    }
                }
                if (loading || reading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        onRelease = { view ->
                            if (view === webView) {
                                readAttempt++
                                readJob?.cancel()
                                readDeadline?.cancel()
                                readJob = null
                                readDeadline = null
                                webView = null
                                runCatching {
                                    view.stopLoading()
                                    view.clearCache(true)
                                    view.clearHistory()
                                    view.webViewClient = WebViewClient()
                                    view.destroy()
                                }
                                runCatching {
                                    val cookies = CookieManager.getInstance()
                                    cookies.removeAllCookies(null)
                                    cookies.flush()
                                    WebStorage.getInstance().deleteAllData()
                                }
                            }
                        },
                        factory = { context ->
                            WebView(context).apply {
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.allowFileAccess = false
                                settings.allowContentAccess = false
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                settings.javaScriptCanOpenWindowsAutomatically = false
                                settings.setSupportMultipleWindows(false)
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = false
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                isHorizontalScrollBarEnabled = true
                                isVerticalScrollBarEnabled = true
                                isScrollbarFadingEnabled = true
                                overScrollMode = android.view.View.OVER_SCROLL_IF_CONTENT_SCROLLS
                                webChromeClient = WebChromeClient()
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                        if (!request.isForMainFrame) return false
                                        if (request.url.scheme?.lowercase() == "https") return false
                                        error = WEB_HTTPS_ONLY
                                        return true
                                    }

                                    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                        if (request.isForMainFrame && request.url.scheme?.lowercase() != "https") {
                                            view.post { if (view === webView) error = WEB_HTTPS_ONLY }
                                            return WebResourceResponse("text/plain", "UTF-8", WEB_HTTPS_ONLY.byteInputStream())
                                        }
                                        return null
                                    }

                                    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                        if (view !== webView) return
                                        page++
                                        stopRead()
                                        error = ""
                                        loading = true
                                        host = academicUrlHost(url)
                                        canGoBack = view.canGoBack()
                                    }

                                    override fun onPageFinished(view: WebView, url: String?) {
                                        if (view !== webView || url != view.url) return
                                        loading = false
                                        host = academicUrlHost(view.url)
                                        canGoBack = view.canGoBack()
                                    }

                                    override fun onReceivedError(view: WebView, request: WebResourceRequest, webError: WebResourceError) {
                                        if (view === webView && request.isForMainFrame && request.url.toString() == view.url) {
                                            loading = false
                                            error = when (webError.errorCode) {
                                                WebViewClient.ERROR_HOST_LOOKUP ->
                                                    "无法解析学校教务网址，请检查当前网络后刷新；也可以改用浏览器打开或截图导入。"
                                                WebViewClient.ERROR_CONNECT ->
                                                    "无法连接学校教务服务器。校外访问通常需要校园网或学校 VPN，请切换网络后刷新；也可以改用浏览器或截图导入。"
                                                WebViewClient.ERROR_TIMEOUT ->
                                                    "连接学校教务服务器超时。学校系统可能暂时无法从当前网络访问，请切换校园网/VPN 或稍后刷新；也可以改用浏览器打开或截图导入。"
                                                else -> WEB_LOAD_FAILED
                                            }
                                        }
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView,
                                        request: WebResourceRequest,
                                        response: WebResourceResponse,
                                    ) {
                                        if (view === webView && request.isForMainFrame && request.url.toString() == view.url) {
                                            loading = false
                                            error = "学校网页返回 HTTP ${response.statusCode}，请刷新重试或关闭改用截图/文件导入。"
                                        }
                                    }

                                    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, sslError: SslError) {
                                        handler.cancel()
                                        if (view === webView && sslError.url == view.url) {
                                            loading = false
                                            error = "学校网页证书验证失败，已停止加载。"
                                        }
                                    }
                                }
                                webView = this
                                loadUrl(school.entryUrl)
                            }
                        },
                    )
                }
            }
        }
    }
}
