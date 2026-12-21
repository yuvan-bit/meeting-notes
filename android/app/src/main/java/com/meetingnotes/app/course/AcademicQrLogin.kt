package com.meetingnotes.app.course

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val QR_ORIGIN = "https://open.work.weixin.qq.com"
private const val QR_POLL_PATH = "/wwopen/sso/l/qrConnect"
private const val QR_SETTINGS_LIMIT = 256 * 1024
private const val QR_IMAGE_LIMIT = 1024 * 1024
private const val QR_POLL_LIMIT = 16 * 1024
private const val QR_INVALID = "学校扫码接口返回异常，请刷新二维码或使用学校网页登录。"

// Session identifiers and authorization codes stay in memory, with no generated toString().
internal class AcademicQrSession(
    internal val key: String,
    internal val appId: String,
    internal val state: String,
    internal val redirect: HttpUrl,
    internal val imageUrl: HttpUrl,
    val image: ByteArray = byteArrayOf(),
    internal val useAuthCode: Boolean = false,
)

internal enum class AcademicQrStatus { WAITING, SCANNED, CANCELED, EXPIRED, CONFIRMED }

internal class AcademicQrPoll(
    val status: AcademicQrStatus,
    val callbackUrl: String? = null,
)

private fun HttpUrl.isQrOrigin() = scheme == "https" && host == "open.work.weixin.qq.com" &&
    port == 443 && username.isEmpty() && password.isEmpty()

private fun HttpUrl.isSchoolCallback(): Boolean = scheme == "https" && host == "cas.hbc.edu.cn" &&
    port == 443 && username.isEmpty() && password.isEmpty() && encodedPath == "/cas/login" &&
    queryParameterValues("client_name") == listOf("QyWeiXinClient") &&
    listOf("code", "auth_code", "ticket").none { it in queryParameterNames } && fragment == null

internal fun academicQrEntryAllowed(url: String): Boolean {
    if (url.length > 16 * 1024) return false
    val entry = url.toHttpUrlOrNull() ?: return false
    val callback = entry.queryParameter("redirect_uri")?.toHttpUrlOrNull() ?: return false
    return entry.isQrOrigin() && entry.encodedPath == "/wwopen/sso/qrConnect" &&
        listOf("appid", "agentid", "redirect_uri", "state").all {
            entry.queryParameterValues(it).size == 1 && !entry.queryParameter(it).isNullOrBlank()
        } && callback.isSchoolCallback() && entry.fragment == null
}

private fun JsonObject.text(name: String): String = (get(name) as? JsonPrimitive)
    ?.takeIf { it.isString }?.content ?: throw IllegalArgumentException(QR_INVALID)

internal fun parseAcademicQrSettings(html: String, entryUrl: String): AcademicQrSession {
    require(html.length <= QR_SETTINGS_LIMIT && academicQrEntryAllowed(entryUrl)) { QR_INVALID }
    // Parse only the JSON assigned by the official page, never execute downloaded JavaScript.
    val assignment = Regex("""window\.settings\s*=\s*(\{.*?\});\s*</script>""", RegexOption.DOT_MATCHES_ALL)
        .find(html)?.groupValues?.get(1) ?: throw IllegalArgumentException(QR_INVALID)
    val settings = Json.parseToJsonElement(assignment).jsonObject
    val entry = requireNotNull(entryUrl.toHttpUrlOrNull())
    val callback = settings.text("redirect_uri").replace("&amp;", "&").toHttpUrlOrNull()
    val expected = entry.queryParameter("redirect_uri")?.toHttpUrlOrNull()
    val image = entry.resolve(settings.text("qrUrl"))
    require(callback != null && callback.isSchoolCallback() && callback == expected) { QR_INVALID }
    require(image != null && image.isQrOrigin() && image.encodedPath == "/wwopen/sso/qrImg") { QR_INVALID }
    require(settings.text("business_type") == "sso" &&
        settings.text("longPollGetUrl") == QR_POLL_PATH &&
        settings.text("appid") == entry.queryParameter("appid") &&
        settings.text("state") == entry.queryParameter("state")) { QR_INVALID }
    val key = settings.text("key")
    require(key.length in 1..256 && image.queryParameter("key") == key) { QR_INVALID }
    // Match the official page's numeric code_type === 1 check, without coercing strings.
    val useAuthCode = (settings["code_type"] as? JsonPrimitive)?.let {
        !it.isString && it.content.toDoubleOrNull() == 1.0
    } == true
    return AcademicQrSession(
        key, settings.text("appid"), settings.text("state"), callback, image,
        useAuthCode = useAuthCode,
    )
}

internal fun parseAcademicQrPoll(raw: String, session: AcademicQrSession): AcademicQrPoll {
    require(raw.length <= QR_POLL_LIMIT) { QR_INVALID }
    val trimmed = raw.trim()
    val json = if (trimmed.startsWith("jsonpCallback(")) {
        Regex("""^jsonpCallback\((.*)\);?$""", RegexOption.DOT_MATCHES_ALL)
            .matchEntire(trimmed)?.groupValues?.get(1) ?: throw IllegalArgumentException(QR_INVALID)
    } else trimmed
    val result = Json.parseToJsonElement(json).jsonObject
    return when (result.text("status")) {
        "QRCODE_SCAN_NEVER" -> AcademicQrPoll(AcademicQrStatus.WAITING)
        "QRCODE_SCAN_ING" -> AcademicQrPoll(AcademicQrStatus.SCANNED)
        "QRCODE_SCAN_FAIL" -> AcademicQrPoll(AcademicQrStatus.CANCELED)
        "QRCODE_SCAN_ERR" -> AcademicQrPoll(AcademicQrStatus.EXPIRED)
        "QRCODE_SCAN_SUCC" -> {
            val redirect = (result["redirect_uri"] as? JsonPrimitive)?.content
                ?.takeIf { it.isNotBlank() }?.replace("&amp;", "&")?.toHttpUrlOrNull() ?: session.redirect
            require(redirect == session.redirect) { QR_INVALID }
            val code = result.text("auth_code")
            require(code.length in 1..2048 && code.none { it.isISOControl() }) { QR_INVALID }
            val callback = session.redirect.newBuilder()
                .setQueryParameter(if (session.useAuthCode) "auth_code" else "code", code)
                .setQueryParameter("state", session.state)
                .setQueryParameter("appid", session.appId).build().toString()
            AcademicQrPoll(AcademicQrStatus.CONFIRMED, callback)
        }
        else -> throw IllegalArgumentException(QR_INVALID)
    }
}

internal class AcademicQrLoginClient(private val userAgent: String) {
    private val jar = object : CookieJar {
        private val cookies = mutableListOf<Cookie>()
        @Synchronized override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            for (cookie in cookies) {
                this.cookies.removeAll { it.name == cookie.name && it.domain == cookie.domain && it.path == cookie.path }
                if (cookie.expiresAt > System.currentTimeMillis()) this.cookies.add(cookie)
            }
        }
        @Synchronized override fun loadForRequest(url: HttpUrl): List<Cookie> {
            cookies.removeAll { it.expiresAt <= System.currentTimeMillis() }
            return cookies.filter { it.matches(url) }
        }
    }
    private val client = OkHttpClient.Builder()
        .cookieJar(jar).followRedirects(false).followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(65, TimeUnit.SECONDS)
        .callTimeout(75, TimeUnit.SECONDS).build()

    suspend fun create(entryUrl: String): AcademicQrSession {
        require(academicQrEntryAllowed(entryUrl)) { QR_INVALID }
        val entry = requireNotNull(entryUrl.toHttpUrlOrNull())
        val html = request(entry, QR_SETTINGS_LIMIT).decodeToString()
        val settings = parseAcademicQrSettings(html, entryUrl)
        val image = request(settings.imageUrl, QR_IMAGE_LIMIT, entry.toString())
        return AcademicQrSession(
            settings.key, settings.appId, settings.state, settings.redirect, settings.imageUrl, image,
            useAuthCode = settings.useAuthCode,
        )
    }

    suspend fun poll(session: AcademicQrSession, lastStatus: String?): AcademicQrPoll {
        val url = requireNotNull(QR_ORIGIN.toHttpUrlOrNull()).newBuilder().encodedPath(QR_POLL_PATH)
            .addQueryParameter("key", session.key)
            .addQueryParameter("redirect_uri", session.redirect.toString())
            .addQueryParameter("appid", session.appId)
            .addQueryParameter("lastStatus", lastStatus.orEmpty())
            .addQueryParameter("callback", "jsonpCallback").build()
        return parseAcademicQrPoll(request(url, QR_POLL_LIMIT).decodeToString(), session)
    }

    private suspend fun request(url: HttpUrl, limit: Int, referer: String? = null): ByteArray =
        suspendCancellableCoroutine { continuation ->
            val request = Request.Builder().url(url).header("User-Agent", userAgent)
                .header("Accept-Language", "zh-CN,zh;q=0.9")
                .apply { if (referer != null) header("Referer", referer) }.build()
            val call = client.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(IOException("扫码连接中断，请刷新后重试。"))
                }
                override fun onResponse(call: Call, response: Response) {
                    try {
                        val bytes = response.use {
                            require(it.isSuccessful) { QR_INVALID }
                            val body = requireNotNull(it.body) { QR_INVALID }
                            require(body.contentLength() <= limit) { QR_INVALID }
                            body.byteStream().use { input ->
                                val output = ByteArrayOutputStream()
                                val buffer = ByteArray(8192)
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count < 0) break
                                    require(output.size() + count <= limit) { QR_INVALID }
                                    output.write(buffer, 0, count)
                                }
                                output.toByteArray()
                            }
                        }
                        if (continuation.isActive) continuation.resume(bytes)
                    } catch (_: Exception) {
                        if (continuation.isActive) continuation.resumeWithException(IOException(QR_INVALID))
                    }
                }
            })
        }
}
