package com.meetingnotes.app.course

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.SslErrorHandler
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebChromeClient
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.meetingnotes.app.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URI

private const val OFFICIAL_COURSE_URL =
    "https://jwxt.hbc.edu.cn/jwglxt/kbcx/xskbcx_cxXskbcxIndex.html?gnmkdm=N2151&layout=default"
private const val COURSE_HOST = "jwxt.hbc.edu.cn"
private const val CAS_HOST = "cas.hbc.edu.cn"
private const val BLOCKED = "仅可在此打开学校和企微扫码页面。请返回课表入口，或使用截图识别。"
private const val NO_LIST = "请在“个人课表查询”中选择学期，点击查询并切换到“列表”，再识别导课。"

/**
 * The CAS wrapper embeds the provider with scrolling disabled. Keep the QR at
 * a scan-friendly width, give the iframe enough vertical room, and let the
 * CAS page scroll instead of clipping the embedded login card.
 */
private val CAS_SCAN_FRAME_LAYOUT_SCRIPT = """
    (() => {
      if (location.hostname !== '$CAS_HOST') return;
      const applyLayout = () => {
        const frame = document.getElementById('qrcodeIframe');
        if (!frame) return;
        let style = document.getElementById('meeting-notes-scan-frame-style');
        if (!style) {
          style = document.createElement('style');
          style.id = 'meeting-notes-scan-frame-style';
          style.textContent = `
            #qcodepc {
              max-height: none !important;
              overflow: visible !important;
            }
            .login-page { overflow: visible !important; }
            .login-container { max-height: none !important; }
            #qrcodeIframe {
              display: block !important;
              width: 189px !important;
              height: 460px !important;
              min-height: 360px !important;
              margin: 0 auto !important;
              border: 0 !important;
              overflow: auto !important;
            }
          `;
          document.head.appendChild(style);
        }
        if (!frame.__meetingNotesLoadObserver) {
          frame.__meetingNotesLoadObserver = true;
          frame.__meetingNotesLoadCount = 0;
          frame.addEventListener('load', () => frame.__meetingNotesLoadCount++);
        }
        const viewportHeight = window.innerHeight || document.documentElement.clientHeight || 0;
        const frameHeight = viewportHeight > 0
          ? Math.max(360, Math.min(520, Math.round(viewportHeight * 0.7)))
          : 460;
        const setImportant = (property, value) => {
          if (frame.style.getPropertyValue(property) !== value ||
              frame.style.getPropertyPriority(property) !== 'important') {
            frame.style.setProperty(property, value, 'important');
          }
        };
        setImportant('display', 'block');
        setImportant('width', '189px');
        setImportant('height', frameHeight + 'px');
        setImportant('min-height', frameHeight + 'px');
        setImportant('max-height', 'none');
        setImportant('margin', '0 auto');
        setImportant('border', '0');
        setImportant('overflow', 'auto');
        if (frame.getAttribute('scrolling') !== 'yes') frame.setAttribute('scrolling', 'yes');
      };
      applyLayout();
      if (!window.__meetingNotesScanFrameObserver) {
        window.__meetingNotesScanFrameObserver = new MutationObserver(applyLayout);
        window.__meetingNotesScanFrameObserver.observe(document.documentElement, {
          childList: true,
          subtree: true,
          attributes: true,
          attributeFilter: ['class', 'height', 'scrolling', 'style', 'width']
        });
      }
    })();
""".trimIndent()

private val CAS_SCAN_FRAME_DIAGNOSTICS_SCRIPT = """
    (() => {
      const frame = document.getElementById('qrcodeIframe');
      if (!frame) return '扫码框未找到';
      const rect = frame.getBoundingClientRect();
      const style = getComputedStyle(frame);
      let clip = { left: 0, top: 0, right: innerWidth, bottom: innerHeight };
      for (let node = frame.parentElement; node; node = node.parentElement) {
        const parentStyle = getComputedStyle(node);
        const clipsX = /^(hidden|clip|auto|scroll)$/.test(parentStyle.overflowX);
        const clipsY = /^(hidden|clip|auto|scroll)$/.test(parentStyle.overflowY);
        if (!clipsX && !clipsY) continue;
        const parentRect = node.getBoundingClientRect();
        if (clipsX) {
          clip.left = Math.max(clip.left, parentRect.left);
          clip.right = Math.min(clip.right, parentRect.right);
        }
        if (clipsY) {
          clip.top = Math.max(clip.top, parentRect.top);
          clip.bottom = Math.min(clip.bottom, parentRect.bottom);
        }
      }
      const visibleWidth = Math.max(0, Math.min(rect.right, clip.right) - Math.max(rect.left, clip.left));
      const visibleHeight = Math.max(0, Math.min(rect.bottom, clip.bottom) - Math.max(rect.top, clip.top));
      const visible = frame.getClientRects().length > 0 && style.display !== 'none' &&
        style.visibility !== 'hidden' && Number(style.opacity) > 0;
      const clipped = visibleWidth * visibleHeight < rect.width * rect.height - 1;
      const injected = !!document.getElementById('meeting-notes-scan-frame-style');
      return '扫码框 ' + Math.round(rect.width) + '×' + Math.round(rect.height) +
        ' CSS px（计算高度 ' + Math.round(parseFloat(style.height) || 0) + '）；' +
        (visible ? '可见' : '隐藏') + '；' + (clipped ? '存在裁切' : '无裁切') +
        '；加载事件 ' + (frame.__meetingNotesLoadCount || 0) +
        '；内部滚动 ' + (frame.getAttribute('scrolling') || '未设置') +
        '；样式注入 ' + (injected ? '已应用' : '未应用');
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

/**
 * Chromium WebViews request a page's favicon automatically. The school CAS
 * site has no /favicon.ico and answers 404, which must not be shown as a
 * failure of the embedded login page. Source maps and touch icons are
 * similarly optional. Documents, frames, scripts and styles still report.
 */
internal fun isIgnorableLoginResource(url: String?): Boolean {
    val path = url?.let { runCatching { URI(it).path }.getOrNull() }?.lowercase().orEmpty()
    if (path.isEmpty()) return false
    val name = path.substringAfterLast('/')
    return name == "favicon.ico" || name == "favicon.png" || name == "favicon.svg" ||
        name.startsWith("apple-touch-icon") || name.endsWith(".map")
}

@Serializable
private data class PortalSnapshot(
    val cells: List<List<String>>,
    val other: Boolean,
    val pending: Boolean,
    val skipped: Int,
)

internal fun parsePortalSnapshot(raw: String): AcademicScreenshotTable {
    require(raw.length <= 512 * 1024) { "课表内容过长，请使用教务文件导入。" }
    val result = Json.decodeFromString<PortalSnapshot>(raw)
    require(result.cells.isNotEmpty()) { NO_LIST }
    require(result.cells.size <= 400 && result.cells.all { row ->
        row.size == 3 && row[0].length <= 8 && row[1].length <= 20 && row[2].length <= 16_384
    }) { "课表格式无法识别，请使用列表截图导入。" }
    val parsed = parsePortalCells(result.cells, result.other)
    return parsed.copy(warnings = buildList {
        if (result.skipped > 0) add("有 ${result.skipped} 行未能确认星期或节次，请对照网页补录。")
        if (result.pending) add("列表中有红色斜体的待筛选课程，请核对并删除未选中的课程。")
        addAll(parsed.warnings)
    })
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun AcademicPortalDialog(onClose: () -> Unit, onTable: (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var webView by remember { mutableStateOf<WebView?>(null) }
    var loading by remember { mutableStateOf(true) }
    var reading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var host by remember { mutableStateOf("") }
    var qrFrameStatus by remember { mutableStateOf("") }
    var qrFrameIssue by remember { mutableStateOf("") }
    var thirdPartyCookiesEnabled by remember { mutableStateOf(false) }
    var page by remember { mutableStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }

    fun openCourseHome() {
        val view = webView ?: return
        error = ""
        loading = true
        view.loadUrl(OFFICIAL_COURSE_URL)
    }

    fun goBack() {
        val view = webView ?: return
        if (view.canGoBack()) view.goBack()
    }

    fun reloadPage() {
        val view = webView ?: return
        error = ""
        loading = true
        view.reload()
    }

    fun readTable() {
        val view = webView ?: return
        if (academicPortalHost(view.url) != COURSE_HOST) {
            error = "登录完成后请先进入学校教务系统的个人课表。"
            return
        }
        val current = page
        fun stillHere() = view === webView && page == current && academicPortalHost(view.url) == COURSE_HOST
        reading = true
        error = ""
        val script = view.resources.openRawResource(R.raw.academic_portal).bufferedReader().use { it.readText() }
        view.evaluateJavascript(script) { result ->
            if (!stillHere()) return@evaluateJavascript
            scope.launch {
                val parsed = try {
                    withContext(Dispatchers.Default) { parsePortalSnapshot(result.orEmpty()) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (stillHere()) {
                        reading = false
                        error = (e as? IllegalArgumentException)?.message?.takeIf {
                            it.length <= 160 && it.any { ch -> ch in '一'..'鿿' }
                        } ?: NO_LIST
                    }
                    return@launch
                }
                if (stillHere()) {
                    reading = false
                    val count = parsed.csv.lineSequence().drop(1).count { it.isNotBlank() }
                    onTable(parsed.csv, (listOf("网页已识别 $count 条课程，请核对学期、周次和作息。") + parsed.warnings).joinToString("\n"))
                }
            }
        }
    }

    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(
                Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("湖北商贸学院", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                        Text(host.ifBlank { "学校教务系统" }, style = MaterialTheme.typography.bodySmall, maxLines = 1)
                    }
                    TextButton(onClick = onClose) { Text("关闭") }
                }

                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(enabled = !loading && !reading, onClick = ::openCourseHome) { Text("教务入口") }
                    TextButton(enabled = canGoBack && !loading && !reading, onClick = ::goBack) { Text("后退") }
                    TextButton(enabled = !loading && !reading, onClick = ::reloadPage) {
                        Text(if (host == CAS_HOST) "刷新二维码" else "刷新")
                    }
                }

                Card(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                    Text(
                        "企微扫码登录由学校网页提供。登录后选学期并查询；共用设备使用后请退出学校账号。",
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 3,
                    )
                }
                if (loading || reading) LinearProgressIndicator(Modifier.fillMaxWidth())
                AndroidView(
                    modifier = Modifier.weight(1f).fillMaxWidth().clipToBounds(),
                    onRelease = { view ->
                        webView = null
                        view.stopLoading()
                        view.webViewClient = WebViewClient()
                        view.destroy()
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
                                    if (academicPortalHost(url) != null) return false
                                    if (request.isForMainFrame) error = BLOCKED
                                    else if (host == CAS_HOST) {
                                        qrFrameIssue = "扫码页的嵌入跳转被安全规则拦截，可能影响二维码显示。"
                                    }
                                    return true
                                }

                                // POST navigations need not pass through shouldOverrideUrlLoading.
                                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                    if (request.isForMainFrame && academicPortalHost(request.url.toString()) == null) {
                                        return WebResourceResponse("text/plain", "UTF-8", BLOCKED.byteInputStream())
                                    }
                                    return null
                                }

                                override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
                                    page++
                                    reading = false
                                    qrFrameStatus = ""
                                    qrFrameIssue = ""
                                    host = academicPortalHost(url).orEmpty()
                                    loading = host.isNotEmpty()
                                    canGoBack = view.canGoBack()
                                    error = if (loading) "" else BLOCKED
                                    if (!loading) view.stopLoading()
                                }

                                override fun onPageFinished(view: WebView, url: String?) {
                                    loading = false
                                    host = academicPortalHost(view.url).orEmpty()
                                    canGoBack = view.canGoBack()
                                    if (host == CAS_HOST) {
                                        val pageAtFinish = page
                                        view.evaluateJavascript(CAS_SCAN_FRAME_LAYOUT_SCRIPT) {
                                            fun updateDiagnostics() {
                                                if (view !== webView || page != pageAtFinish || host != CAS_HOST) return
                                                view.evaluateJavascript(CAS_SCAN_FRAME_DIAGNOSTICS_SCRIPT) { result ->
                                                    if (view !== webView || page != pageAtFinish || host != CAS_HOST) return@evaluateJavascript
                                                    val diagnostics = runCatching {
                                                        Json.decodeFromString<String>(result.orEmpty())
                                                    }.getOrDefault("")
                                                    if (diagnostics.isNotBlank()) qrFrameStatus = diagnostics
                                                }
                                            }
                                            updateDiagnostics()
                                            view.postDelayed(::updateDiagnostics, 700)
                                            view.postDelayed(::updateDiagnostics, 1800)
                                        }
                                    }
                                }

                                override fun onReceivedError(view: WebView, request: WebResourceRequest, webError: WebResourceError) {
                                    if (request.isForMainFrame) {
                                        loading = false
                                        error = "教务页面加载失败，请检查网络后刷新，或关闭页面改用截图导入。"
                                    } else if (host == CAS_HOST && !isIgnorableLoginResource(request.url.toString())) {
                                        qrFrameIssue = "嵌入登录页面资源加载失败（网络错误 ${webError.errorCode}），可能影响二维码显示。"
                                    }
                                }

                                override fun onReceivedHttpError(
                                    view: WebView,
                                    request: WebResourceRequest,
                                    response: WebResourceResponse,
                                ) {
                                    if (request.isForMainFrame) {
                                        loading = false
                                        error = "学校网页返回 HTTP ${response.statusCode}。可刷新重试，或关闭页面改用截图导入。"
                                    } else if (host == CAS_HOST && !isIgnorableLoginResource(request.url.toString())) {
                                        qrFrameIssue = "嵌入登录页面资源返回 HTTP ${response.statusCode}，可能影响二维码显示。"
                                    }
                                }

                                override fun onReceivedSslError(
                                    view: WebView,
                                    handler: SslErrorHandler,
                                    sslError: android.net.http.SslError,
                                ) {
                                    if (host == CAS_HOST) {
                                        qrFrameIssue = "嵌入登录页面证书验证失败，可能影响二维码显示。"
                                    } else {
                                        loading = false
                                        error = "学校网页证书验证失败，已停止加载。请稍后重试，或改用截图导入。"
                                    }
                                    handler.cancel()
                                }
                            }
                            webView = this
                            thirdPartyCookiesEnabled = CookieManager.getInstance().acceptThirdPartyCookies(this)
                            loadUrl(OFFICIAL_COURSE_URL)
                        }
                    },
                )
                val status = when {
                    error.isNotBlank() -> error
                    reading -> "正在读取当前课表列表…"
                    loading -> "正在加载${host.takeIf { it.isNotBlank() }?.let { " $it" } ?: "学校页面"}…"
                    host == CAS_HOST -> qrFrameIssue.ifBlank {
                        qrFrameStatus.ifBlank {
                            "扫码区域可上下滑动查看；刷新可重新获取。三方 Cookie ${if (thirdPartyCookiesEnabled) "已开启" else "已关闭"}。"
                        }
                    }
                    else -> "网页列表可左右滑动或双指缩放。应用不会自动读取页面内容。"
                }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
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
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !loading && !reading && host == COURSE_HOST,
                        onClick = ::readTable,
                    ) { Text(if (reading) "正在识别…" else "识别当前课表") }
                }
            }
        }
    }
}
