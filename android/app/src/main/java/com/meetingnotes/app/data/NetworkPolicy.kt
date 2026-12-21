package com.meetingnotes.app.data

import com.meetingnotes.app.BuildConfig

object NetworkPolicy {
    val configuredServerUrl: String
        get() = BuildConfig.PUBLIC_BASE_URL.trim().trimEnd('/')

    val allowsCleartext: Boolean
        get() = BuildConfig.DEBUG

    /** The stored address remains the identity of retained files and outboxes. */
    fun requestServerUrl(storedUrl: String): String =
        ServerEndpoint.resolve(storedUrl, configuredServerUrl)

    fun connectionError(error: java.io.IOException): String = when (error) {
        is javax.net.ssl.SSLException -> "安全连接校验失败，请检查手机日期、时间和网络后重试"
        is java.net.UnknownHostException -> "暂时无法解析服务地址，请检查网络或更换网络后重试"
        is java.net.SocketTimeoutException -> "连接服务超时，请稍后重试或更换网络"
        else -> "无法连接服务，请检查网络后重试"
    }

    fun isInsecure(url: String): Boolean =
        url.trim().startsWith("http://", ignoreCase = true)

    fun validate(url: String): String? {
        val trimmed = url.trim().trimEnd('/')
        if (trimmed.isEmpty()) return "请填写服务器地址"
        if (!trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return "服务器地址必须以 https:// 开头"
        }
        if (isInsecure(trimmed) && !allowsCleartext) {
            return "正式版只允许 HTTPS 服务器地址，请改用 https:// 地址"
        }
        val parsed = runCatching { java.net.URI(trimmed) }.getOrNull()
        if (parsed?.host.isNullOrBlank() || parsed?.rawUserInfo != null || parsed?.rawQuery != null || parsed?.rawFragment != null) {
            return "服务器地址格式无效"
        }
        if (parsed == null || (parsed.port != -1 && parsed.port !in 1..65535) ||
            !Regex("(?:/[A-Za-z0-9_-]+)*").matches(parsed.rawPath.orEmpty())) {
            return "服务器地址仅支持普通路径，不能包含编码字符或相对路径"
        }
        return null
    }

    fun pairingWarning(url: String): String? =
        if (isInsecure(url)) {
            "此地址使用明文 HTTP，配对令牌和录音可能被网络中的其他人窃听。建议改用 https:// 地址；仅在本机调试时可继续。"
        } else {
            null
        }
}
