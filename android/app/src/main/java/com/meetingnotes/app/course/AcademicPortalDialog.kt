package com.meetingnotes.app.course

import com.meetingnotes.app.ui.theme.AdaptiveShape
import com.meetingnotes.app.ui.rememberDialogWindowInsets

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Log
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.SslErrorHandler
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebChromeClient
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.R
import com.meetingnotes.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.coroutines.resume
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

private const val OFFICIAL_COURSE_URL =
    "https://jwxt.hbc.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default"
private const val COURSE_HOST = "jwxt.hbc.edu.cn"
private const val CAS_HOST = "cas.hbc.edu.cn"
private const val BLOCKED = "仅可在此打开学校和企微扫码页面。请返回课表入口，或使用截图识别。"
private const val NO_LIST = "当前页面未找到可导入的课程。请确认学年、学期已选对并查询。若仍无法识别，可切换“列表”后重试，或使用教务列表截图。"

// Preview diagnostics contain no query, fragment, cookies, page text, or authorization values.
private fun tracePortal(event: String, url: String? = null) {
    if (!BuildConfig.PORTAL_UI_PREVIEW) return
    val uri = url?.let { runCatching { URI(it) }.getOrNull() }
    val location = uri?.let { "${it.scheme}://${it.host}${it.rawPath.orEmpty()}" }.orEmpty()
    Log.i("AcademicPortal", "$event $location")
}

// Keep the school-generated state and service callback in the existing CAS session.
private val CAS_QR_ENTRY_SCRIPT = """
    (() => {
      if (location.hostname !== '$CAS_HOST') return null;
      const frame = document.getElementById('qrcodeIframe');
      if (!frame) return null;
      const url = frame.src;
      // Stop the hidden school's duplicate poll. Native requests own the displayed QR.
      frame.remove();
      return url;
    })();
""".trimIndent()

internal fun academicPortalHost(url: String?): String? {
    val uri = url?.let { runCatching { URI(it) }.getOrNull() } ?: return null
    if (!uri.scheme.equals("https", true) || uri.port !in listOf(-1, 443) || uri.rawUserInfo != null) return null
    val host = uri.host?.lowercase() ?: return null
    return host.takeIf {
        it == "hbc.edu.cn" || it.endsWith(".hbc.edu.cn") ||
            it == "open.work.weixin.qq.com" || it == "login.work.weixin.qq.com"
    }
}

/** CAS currently redirects its HTTPS service to an HTTP school URL after authentication. */
internal fun academicPortalHttpsUpgrade(url: String): String? {
    val parsed = url.toHttpUrlOrNull() ?: return null
    if (parsed.scheme != "http" || parsed.port != 80 ||
        parsed.host !in setOf(COURSE_HOST, CAS_HOST) || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
    return parsed.newBuilder().scheme("https").port(443).build().toString()
}

@Serializable
internal data class PortalSnapshot(
    val cells: List<List<String>>,
    val other: Boolean,
    val pending: Boolean,
    val skipped: Int,
    val state: String = "ready",
    val action: String = "",
    val errorPhase: String = "",
    val errorName: String = "",
)

internal fun decodePortalSnapshot(raw: String): PortalSnapshot {
    require(raw.length <= 512 * 1024) { "课表内容过长，请使用教务文件导入。" }
    require(raw.isNotBlank() && raw != "null") { "学校页面未返回课表，请等待页面加载完成后重试。" }
    val result = try {
        Json.decodeFromString<PortalSnapshot>(raw)
    } catch (_: Exception) {
        throw IllegalArgumentException("学校页面返回的课表格式无法识别，请刷新后重试，或使用教务列表截图。")
    }
    require(result.state != "wrong_page") { "登录完成后请先进入学校教务系统的个人课表。" }
    require(result.state != "script_error") { "读取学校页面时出现异常，请刷新后重试，或使用教务列表截图。" }
    require(result.state in setOf("ready", "empty", "waiting") && result.action in setOf("", "list", "query")) {
        "学校页面返回的识别状态无法确认，请刷新后重试。"
    }
    return result
}

internal fun academicPortalReadScript(script: String, allowListSwitch: Boolean, allowQuery: Boolean): String = script
    .replace("__PORTAL_ALLOW_LIST_SWITCH__", allowListSwitch.toString())
    .replace("__PORTAL_ALLOW_QUERY__", allowQuery.toString())

/** One user action has one deadline and at most one resumed read after main-page navigation. */
internal data class AcademicPortalReadFlow(
    val deadlineMillis: Long,
    val waitingForPage: Boolean = false,
    val resumed: Boolean = false,
) {
    fun navigated(now: Long): AcademicPortalReadFlow? =
        if (now >= deadlineMillis || resumed) null else copy(waitingForPage = true)

    fun pageReady(now: Long): AcademicPortalReadFlow? =
        if (now >= deadlineMillis || resumed || !waitingForPage) null else copy(waitingForPage = false, resumed = true)
}

internal fun parsePortalSnapshot(raw: String): AcademicScreenshotTable {
    val result = decodePortalSnapshot(raw)
    require(result.cells.isNotEmpty()) { NO_LIST }
    require(result.cells.size <= 400 && result.cells.all { row ->
        row.size in setOf(3, 5) && row[0].length <= 8 && row[1].length <= 20 && row[2].length <= 16_384 &&
            (row.size == 3 || row[3].length <= 5 && row[4].length <= 5 &&
                (row[3].isEmpty() && row[4].isEmpty() ||
                    Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]").matches(row[3]) &&
                    Regex("(?:[01][0-9]|2[0-3]):[0-5][0-9]").matches(row[4]) && row[3] < row[4]))
    }) { "课表格式无法识别，请使用列表截图导入。" }
    val parsed = parsePortalCells(result.cells, result.other)
    return parsed.copy(warnings = buildList {
        if (result.skipped > 0) add("有 ${result.skipped} 行未能确认星期或节次，请对照网页补录。")
        if (result.pending) add("列表中有红色斜体的待筛选课程，请核对并删除未选中的课程。")
        addAll(parsed.warnings)
    })
}

/** Bounds a missing WebView callback and waits for a single list/query action to finish. */
internal suspend fun readAcademicPortalTable(
    script: String,
    timeoutMillis: Long = 12_000,
    allowPageActions: Boolean = true,
    evaluate: (String, (String?) -> Unit) -> Unit,
    onProgress: (String) -> Unit = {},
): AcademicScreenshotTable = withTimeout(timeoutMillis) {
    var allowListSwitch = allowPageActions
    var allowQuery = allowPageActions
    var waiting = false
    var snapshot: String? = null
    while (snapshot == null) {
        val raw = suspendCancellableCoroutine<String> { continuation ->
            evaluate(academicPortalReadScript(script, allowListSwitch, allowQuery)) { result ->
                if (continuation.isActive) continuation.resume(result.orEmpty())
            }
        }
        val state = withContext(Dispatchers.Default) { decodePortalSnapshot(raw) }
        if (state.cells.isNotEmpty()) {
            snapshot = raw
        } else {
            when (state.action) {
                "list" -> {
                    allowListSwitch = false
                    waiting = true
                    onProgress("已切换列表，正在读取课程…")
                }
                "query" -> {
                    allowQuery = false
                    waiting = true
                    onProgress("正在查询所选学期的课表…")
                }
                else -> require(waiting) { NO_LIST }
            }
            delay(600)
        }
    }
    onProgress("正在整理课程与上课周次…")
    withContext(Dispatchers.Default) { parsePortalSnapshot(requireNotNull(snapshot)) }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun AcademicPortalDialog(onClose: () -> Unit, onTable: (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reading by remember { mutableStateOf(false) }
    var readMessage by remember { mutableStateOf("") }
    var readJob by remember { mutableStateOf<Job?>(null) }
    var readAttempt by remember { mutableStateOf(0) }
    var readFlow by remember { mutableStateOf<AcademicPortalReadFlow?>(null) }
    var readDeadlineJob by remember { mutableStateOf<Job?>(null) }
    var error by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var qrJob by remember { mutableStateOf<Job?>(null) }
    var qrImage by remember { mutableStateOf<ImageBitmap?>(null) }
    var qrFlow by remember { mutableStateOf(AcademicQrFlow()) }
    var nativeQr by remember { mutableStateOf(false) }
    var schoolPage by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    DisposableEffect(Unit) {
        onDispose { qrJob?.cancel(); readJob?.cancel(); readDeadlineJob?.cancel() }
    }

    fun stopReadTask() {
        readAttempt++
        readJob?.cancel()
        readJob = null
        reading = false
        readMessage = ""
    }

    fun cancelRead() {
        stopReadTask()
        readDeadlineJob?.cancel()
        readDeadlineJob = null
        readFlow = null
    }

    fun failPortal(message: String) {
        cancelRead()
        qrJob?.cancel()
        qrImage = null
        qrFlow = qrFlow.failed(page, message)
        loading = false
        if (!nativeQr) error = message
    }

    fun startQrLogin(view: WebView, entryUrl: String, currentPage: Int) {
        if (view !== webView || currentPage != page || schoolPage || !nativeQr ||
            !qrFlow.acceptsEntry(currentPage) || qrJob?.isActive == true) return
        qrJob = scope.launch {
            qrImage = null
            try {
                val client = AcademicQrLoginClient(view.settings.userAgentString)
                val session = client.create(entryUrl)
                val bitmap = withContext(Dispatchers.Default) {
                    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeByteArray(session.image, 0, session.image.size, options)
                    require(options.outWidth in 64..2048 && options.outHeight in 64..2048)
                    requireNotNull(BitmapFactory.decodeByteArray(session.image, 0, session.image.size))
                }
                qrImage = bitmap.asImageBitmap()
                qrFlow = qrFlow.ready(currentPage)
                tracePortal("qr_ready")
                var lastStatus: String? = null
                var failures = 0
                val started = android.os.SystemClock.elapsedRealtime()
                delay(2000)
                while (isActive && view === webView && currentPage == page && nativeQr) {
                    if (android.os.SystemClock.elapsedRealtime() - started > 5 * 60 * 1000) {
                        qrImage = null
                        qrFlow = qrFlow.polled(currentPage, AcademicQrStatus.EXPIRED)
                        break
                    }
                    val result = try {
                        client.poll(session, lastStatus).also { failures = 0 }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        failures++
                        if (failures >= 3) throw java.io.IOException()
                        tracePortal("poll_retry_$failures")
                        delay(3000)
                        continue
                    }
                    qrFlow = qrFlow.polled(currentPage, result.status)
                    tracePortal("poll_${result.status}")
                    when (result.status) {
                        AcademicQrStatus.WAITING -> {
                            lastStatus = null
                            qrImage = bitmap.asImageBitmap()
                        }
                        AcademicQrStatus.SCANNED -> {
                            lastStatus = "QRCODE_SCAN_ING"
                            qrImage = null
                        }
                        AcademicQrStatus.CANCELED -> {
                            lastStatus = "QRCODE_SCAN_FAIL"
                            qrImage = bitmap.asImageBitmap()
                        }
                        AcademicQrStatus.EXPIRED -> {
                            qrImage = null
                            break
                        }
                        AcademicQrStatus.CONFIRMED -> {
                            qrImage = null
                            schoolPage = true
                            // Reuse the original WebView, whose CAS cookies created this login.
                            tracePortal("callback_submitted", result.callbackUrl)
                            view.loadUrl(requireNotNull(result.callbackUrl))
                            break
                        }
                    }
                    delay(2000)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (view === webView && page == currentPage && nativeQr) {
                    qrImage = null
                    qrFlow = qrFlow.failed(currentPage, "扫码连接暂不可用，请刷新或使用学校网页登录。")
                    tracePortal("qr_request_failed")
                }
            }
        }
    }

    fun openCourseHome() {
        val view = webView ?: return
        cancelRead()
        qrJob?.cancel()
        qrImage = null
        page++
        qrFlow = AcademicQrFlow(page)
        schoolPage = false
        error = ""
        loading = true
        view.loadUrl(OFFICIAL_COURSE_URL)
    }

    fun goBack() {
        val view = webView ?: return
        if (view.canGoBack()) view.goBack()
    }

    fun reloadPage() {
        if (nativeQr || host == CAS_HOST) {
            openCourseHome()
            return
        }
        val view = webView ?: return
        cancelRead()
        qrJob?.cancel()
        qrImage = null
        error = ""
        loading = true
        view.reload()
    }

    fun readTable(afterNavigation: Boolean = false) {
        if (reading) return
        val view = webView ?: run {
            error = "学校页面尚未准备好，请稍后重试。"
            return
        }
        if (academicPortalHost(view.url) != COURSE_HOST) {
            error = "登录完成后请先进入学校教务系统的个人课表。"
            return
        }
        if (!afterNavigation) {
            cancelRead()
            val flow = AcademicPortalReadFlow(android.os.SystemClock.elapsedRealtime() + 12_000)
            readFlow = flow
            readDeadlineJob = scope.launch {
                delay((flow.deadlineMillis - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(1))
                if (readFlow?.deadlineMillis == flow.deadlineMillis) {
                    cancelRead()
                    error = "读取课表超时。请确认网页已显示课程后重试，或切换“列表”后识别。"
                    tracePortal("table_read_timeout")
                }
            }
        }
        val remaining = (readFlow?.deadlineMillis ?: 0) - android.os.SystemClock.elapsedRealtime()
        if (remaining <= 0) {
            cancelRead()
            error = "读取课表超时，请等待课表加载完成后重试。"
            return
        }
        val current = page
        val attempt = ++readAttempt
        fun stillHere() = view === webView && page == current && academicPortalHost(view.url) == COURSE_HOST
        reading = true
        readMessage = "正在读取当前课表…"
        error = ""
        tracePortal("table_read_started", view.url)
        readJob = scope.launch {
            try {
                val script = view.resources.openRawResource(R.raw.academic_portal).bufferedReader().use { it.readText() }
                val parsed = readAcademicPortalTable(script, timeoutMillis = remaining, allowPageActions = !afterNavigation,
                    evaluate = { code, callback ->
                        if (!stillHere()) throw CancellationException()
                        view.evaluateJavascript(code, callback)
                    },
                    onProgress = { readMessage = it },
                )
                if (stillHere()) {
                    tracePortal("table_read_ready")
                    readDeadlineJob?.cancel()
                    readDeadlineJob = null
                    readFlow = null
                    reading = false
                    val count = parsed.csv.lineSequence().drop(1).count { it.isNotBlank() }
                    onTable(parsed.csv, (listOf("网页已识别 $count 条课程，请核对学期、周次和作息。") + parsed.warnings).joinToString("\n"))
                }
            } catch (_: TimeoutCancellationException) {
                if (stillHere()) error = "读取课表超时。请确认网页已显示课程后重试，或切换“列表”后识别。"
                tracePortal("table_read_timeout")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (stillHere()) error = (e as? IllegalArgumentException)?.message?.takeIf {
                    it.length <= 180 && it.any { ch -> ch in '一'..'鿿' }
                } ?: "读取课表失败，请刷新后重试，或使用教务列表截图。"
                tracePortal("table_read_failed")
            } finally {
                if (attempt == readAttempt) {
                    readDeadlineJob?.cancel()
                    readDeadlineJob = null
                    readFlow = null
                    reading = false
                    readMessage = ""
                    readJob = null
                }
            }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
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
                        Text("湖北商贸学院", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(host.ifBlank { "学校教务系统" }, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    }
                    TextButton(onClick = onClose) { Text("关闭") }
                }

                if (!nativeQr) Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (host == COURSE_HOST) {
                        Button(enabled = !reading, onClick = { readTable() }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(if (reading) "正在识别…" else "识别当前课表")
                        }
                    } else {
                        TextButton(enabled = !loading && !reading, onClick = ::openCourseHome) { Text("教务入口") }
                    }
                    TextButton(enabled = canGoBack && !loading && !reading, onClick = ::goBack) { Text("后退") }
                    TextButton(enabled = !loading && !reading, onClick = ::reloadPage) {
                        Text(if (host == CAS_HOST) "刷新二维码" else "刷新")
                    }
                }

                if (!nativeQr) Surface(
                    shape = AdaptiveShape(RoundedCornerShape(14.dp)), modifier = Modifier.fillMaxWidth(),
                    color = if (error.isNotBlank()) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        if (error.isNotBlank()) error
                        else if (reading) readMessage
                        else if (readFlow?.waitingForPage == true) "正在等待学校查询结果…"
                        else if (host == COURSE_HOST) "选好学年、学期后，点击“识别当前课表”。将读取当前网格或列表，未查询时自动查询。"
                        else "企微扫码登录由学校网页提供。登录后选学期并查询；共用设备使用后请退出学校账号。",
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        color = if (error.isNotBlank()) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (loading || reading) LinearProgressIndicator(Modifier.fillMaxWidth())
                Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                  AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    onRelease = { view ->
                        cancelRead()
                        webView = null
                        view.stopLoading()
                        view.webViewClient = WebViewClient()
                        view.destroy()
                    },
                    factory = { context ->
                        if (BuildConfig.PORTAL_UI_PREVIEW) WebView.setWebContentsDebuggingEnabled(true)
                        WebView(context).apply {
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.javaScriptCanOpenWindowsAutomatically = false
                            settings.setSupportMultipleWindows(false)
                            // Honor the page's mobile viewport without shrinking a wide course list to fit.
                            settings.useWideViewPort = true
                            settings.loadWithOverviewMode = false
                            settings.setSupportZoom(true)
                            settings.builtInZoomControls = true
                            settings.displayZoomControls = false
                            isHorizontalScrollBarEnabled = true
                            isVerticalScrollBarEnabled = true
                            isScrollbarFadingEnabled = true
                            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                            webChromeClient = WebChromeClient()
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                    val url = request.url.toString()
                                    if (!request.isForMainFrame && url == "about:blank") return false
                                    if (request.isForMainFrame && request.method == "GET") {
                                        val secure = academicPortalHttpsUpgrade(url)
                                        if (secure != null) {
                                            tracePortal("upgrade_main_navigation", url)
                                            view.loadUrl(secure)
                                            return true
                                        }
                                    }
                                    if (academicPortalHost(url) != null) return false
                                    if (request.isForMainFrame) {
                                        tracePortal("blocked_main_navigation", url)
                                        failPortal(BLOCKED)
                                    }
                                    return true
                                }

                                // POST navigations need not pass through shouldOverrideUrlLoading.
                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                    if (request.isForMainFrame && academicPortalHost(request.url.toString()) == null) {
                                        tracePortal("blocked_main_request", request.url.toString())
                                        view.post {
                                            if (view === webView && request.url.toString() == view.url) failPortal(BLOCKED)
                                        }
                                        return WebResourceResponse("text/plain", "UTF-8", BLOCKED.byteInputStream())
                                    }
                                    return null
                                }

                                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                    tracePortal("page_started", url)
                                    val completing = qrFlow.phase == AcademicQrPhase.COMPLETING
                                    val interruptedRead = reading || readFlow?.waitingForPage == true
                                    val nextFlow = readFlow?.navigated(android.os.SystemClock.elapsedRealtime())
                                    val continueRead = interruptedRead && nextFlow != null &&
                                        academicPortalHost(url) == COURSE_HOST &&
                                        runCatching { URI(url.orEmpty()).path.startsWith("/jwglxt/kbcx/") }.getOrDefault(false)
                                    page++
                                    if (continueRead) {
                                        stopReadTask()
                                        readFlow = nextFlow
                                    } else cancelRead()
                                    qrJob?.cancel()
                                    qrImage = null
                                    qrFlow = AcademicQrFlow(page)
                                    host = academicPortalHost(url).orEmpty()
                                    nativeQr = host == CAS_HOST && !schoolPage && !completing
                                    loading = host.isNotEmpty()
                                    canGoBack = view.canGoBack()
                                    error = when {
                                        !loading -> BLOCKED
                                        interruptedRead && !continueRead -> "页面再次跳转，已停止本次识别。请等待课表加载完成后重试。"
                                        else -> ""
                                    }
                                    if (!loading) view.stopLoading()
                                }

                                override fun onPageFinished(view: WebView, url: String?) {
                                    if (view !== webView || url != view.url) return
                                    tracePortal("page_finished", url)
                                    loading = false
                                    host = academicPortalHost(view.url).orEmpty()
                                    canGoBack = view.canGoBack()
                                    if (readFlow?.waitingForPage == true && host == COURSE_HOST) {
                                        val resumed = readFlow?.pageReady(android.os.SystemClock.elapsedRealtime())
                                        if (resumed == null) {
                                            cancelRead()
                                            error = "读取课表超时，请等待课表加载完成后重试。"
                                        } else {
                                            readFlow = resumed
                                            readTable(afterNavigation = true)
                                        }
                                    }
                                    if (BuildConfig.PORTAL_UI_PREVIEW && host == COURSE_HOST) {
                                        view.evaluateJavascript("""
                                            JSON.stringify({
                                              year: !!document.querySelector('#xnm, [name=xnm]'),
                                              term: !!document.querySelector('#xqm, [name=xqm]'),
                                              query: !!document.querySelector('#search_go, #btn_query'),
                                              viewportHeight: innerHeight,
                                              viewportWidth: innerWidth
                                            })
                                        """.trimIndent()) { result -> tracePortal("course_controls $result") }
                                    }
                                    if (host == CAS_HOST && nativeQr && !schoolPage) {
                                        val pageAtFinish = page
                                        // Claim before scheduling JavaScript, so duplicate finishes cannot race.
                                        qrFlow = qrFlow.claimEntry(pageAtFinish) ?: return
                                        // CAS updates the generated redirect_uri after 100 ms.
                                        view.postDelayed({
                                            if (view !== webView || pageAtFinish != page || schoolPage ||
                                                !qrFlow.acceptsEntry(pageAtFinish)) return@postDelayed
                                            view.evaluateJavascript(CAS_QR_ENTRY_SCRIPT) { result ->
                                                if (view !== webView || pageAtFinish != page || schoolPage ||
                                                    !qrFlow.acceptsEntry(pageAtFinish) || qrJob?.isActive == true) return@evaluateJavascript
                                                val entry = runCatching { Json.decodeFromString<String>(result.orEmpty()) }.getOrNull()
                                                if (entry != null && academicQrEntryAllowed(entry)) {
                                                    startQrLogin(view, entry, pageAtFinish)
                                                } else {
                                                    qrFlow = qrFlow.failed(pageAtFinish, "学校暂未提供扫码入口，请刷新或使用学校网页登录。")
                                                    tracePortal("entry_unavailable")
                                                }
                                            }
                                        }, 250)
                                    }
                                }

                                override fun onReceivedError(view: WebView, request: WebResourceRequest, webError: WebResourceError) {
                                    if (request.isForMainFrame && view === webView && request.url.toString() == view.url) {
                                        tracePortal("main_network_error_${webError.errorCode}", request.url.toString())
                                        failPortal("教务页面加载失败，请检查网络后刷新，或关闭页面改用截图导入。")
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    response: WebResourceResponse,
                                ) {
                                    if (request.isForMainFrame && view === webView && request.url.toString() == view.url) {
                                        tracePortal("main_http_${response.statusCode}", request.url.toString())
                                        failPortal("学校网页返回 HTTP ${response.statusCode}。可刷新重试，或关闭页面改用截图导入。")
                                    }
                                }

                                override fun onReceivedSslError(
                                    view: WebView,
                                    handler: SslErrorHandler,
                                    sslError: android.net.http.SslError,
                                ) {
                                    handler.cancel()
                                    tracePortal("ssl_error_${sslError.primaryError}", sslError.url)
                                    if (view === webView && sslError.url == view.url) {
                                        failPortal("学校网页证书验证失败，已停止加载。请稍后重试，或改用截图导入。")
                                    }
                                }
                            }
                            webView = this
                            loadUrl(OFFICIAL_COURSE_URL)
                        }
                    },
                  )
                  if (nativeQr) AcademicQrLoginPanel(
                      image = qrImage, flow = qrFlow, onRefresh = ::reloadPage,
                      onSchoolPage = {
                          qrJob?.cancel()
                          qrImage = null
                          schoolPage = true
                          nativeQr = false
                          webView?.reload()
                      },
                  )
                }
                val status = when {
                    error.isNotBlank() -> error
                    reading -> readMessage
                    loading -> "正在加载${host.takeIf { it.isNotBlank() }?.let { " $it" } ?: "学校页面"}…"
                    host == CAS_HOST -> "由学校完成身份验证，登录后自动进入课表查询。"
                    else -> "网页列表可左右滑动或双指缩放。应用不会自动读取页面内容。"
                }
                if (!nativeQr && error.isBlank() && !reading) Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = AdaptiveShape(RoundedCornerShape(12.dp)),
                    color = if (error.isNotBlank()) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
                ) {
                    Text(
                        status,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                        color = if (error.isNotBlank()) MaterialTheme.colorScheme.onErrorContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                    )
                }
            }
        }
    }
}
