package com.meetingnotes.app.course

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Academic system families. Only families with an in-app reader are offered for web import. */
internal enum class AcademicSystem(val label: String) {
    KingoSoft("青果教务"),
}

/**
 * A school portal that can be opened in the in-app browser.
 * Entry pages are HTTPS only; student credentials are entered on the school's own page and are never read by the app.
 */
internal data class AcademicSchool(
    val id: String,
    val name: String,
    val entryUrl: String,
    val system: AcademicSystem,
    val guide: String,
)

private const val KINGOSOFT_PRESET_GUIDE =
    "请学生自行登录；进入“主控 → 教学安排 → 学期课表”，等整学期课表显示后点“读取当前课表”。登录仅保留在本次网页会话，关闭后清除。"

private const val KINGOSOFT_CUSTOM_GUIDE =
    "请学生自行登录，打开整学期的课表页面（不是单周课表），等课表显示后点“读取当前课表”。当前通用适配支持青果（KINGOSOFT）教务；登录仅保留在本次网页会话，关闭后清除。"

internal object AcademicSchoolDirectory {
    val schools: List<AcademicSchool> = listOf(
        AcademicSchool(
            id = "wuhan-city-college",
            name = "武汉城市学院",
            entryUrl = "https://jw.wic.edu.cn/cas/login.action",
            system = AcademicSystem.KingoSoft,
            guide = KINGOSOFT_PRESET_GUIDE,
        ),
    )
}

private val ipv4Pattern = Regex("[0-9]+(?:\\.[0-9]+){3}")
private val hostLabelPattern = Regex("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?")

private fun invalidUrl(message: String): Nothing = throw IllegalArgumentException(message)

/** Normalizes a user-entered school entry URL and rejects non-HTTPS, local or credential-bearing targets. */
internal fun normalizeAcademicSchoolUrl(raw: String): String {
    val input = raw.trim()
    if (input.isEmpty()) invalidUrl("请输入学校教务网址，例如 https://jw.example.edu.cn/")
    if (input.length > 2048 || input.any { it.isWhitespace() || it.isISOControl() }) {
        invalidUrl("网址过长或包含空格等无效字符，请检查后重试。")
    }
    val lower = input.lowercase()
    val candidate = when {
        lower.startsWith("https://") -> input
        lower.startsWith("http://") -> "https://" + input.substring("http://".length)
        "://" in input -> invalidUrl("仅支持 HTTPS 教务网址，请填写以 https:// 开头的学校地址。")
        else -> "https://$input"
    }
    val parsed = candidate.toHttpUrlOrNull()
        ?: invalidUrl("网址格式不正确，请填写学校教务系统的 HTTPS 地址。")
    if (parsed.scheme != "https") invalidUrl("仅支持 HTTPS 教务网址。")
    if (parsed.port !in 1..65535) invalidUrl("网址端口无效，请使用默认 HTTPS 端口或正确的端口号。")
    if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) {
        invalidUrl("网址不能包含账号或密码，请在打开的学校页面中自行登录。")
    }
    val host = parsed.host.lowercase()
    val labels = host.split('.')
    val ipv6 = ':' in host || '[' in host
    val privateHost = host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local") ||
        host.endsWith(".internal") || host.endsWith(".lan") || ipv6 || ipv4Pattern.matches(host) ||
        labels.size < 2 || labels.any { !hostLabelPattern.matches(it) }
    if (privateHost) {
        invalidUrl("请输入学校教务系统的公网域名网址，不支持本机、局域网或 IP 地址。")
    }
    return parsed.newBuilder().fragment(null).build().toString()
}

/** Builds a custom-school target. First release only supports the KINGOSOFT reader for custom URLs. */
internal fun customAcademicSchool(rawUrl: String): AcademicSchool {
    val url = normalizeAcademicSchoolUrl(rawUrl)
    val host = url.toHttpUrlOrNull()?.host.orEmpty()
    return AcademicSchool(
        id = "custom-$host",
        name = host,
        entryUrl = url,
        system = AcademicSystem.KingoSoft,
        guide = KINGOSOFT_CUSTOM_GUIDE,
    )
}

internal fun academicUrlHost(url: String?): String =
    url?.let { runCatching { it.toHttpUrlOrNull()?.host }.getOrNull() }.orEmpty()
