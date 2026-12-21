package com.meetingnotes.app.data.chat

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale

object ChatText {

    private val whitespace = Regex("[\\s\\p{Zs}]+")

    fun normalize(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC)
            .trim()
            .replace(whitespace, " ")

    fun key(value: String): String = normalize(value).lowercase(Locale.ROOT)

    fun hash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(key(value).toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun isHiddenDetail(value: String): Boolean {
        val text = normalize(value)
        if (text.isBlank()) return true
        val patterns = listOf(
            Regex("^\\d*\\s*条新消息$"),
            Regex("^你收到(了)?(一|\\d+)条新消息$"),
            Regex("^收到(了)?(一|\\d+)条新消息$"),
            Regex("^有新消息$"),
            Regex("^\\[.*\\]\\s*\\d+条新消息$"),
        )
        return patterns.any { it.matches(text) }
    }

    fun stripSender(value: String): Pair<String?, String> {
        val text = normalize(value)
        val match = Regex("^([^：:]{1,20})[：:]\\s*(.+)$").find(text)
        if (match != null) {
            val sender = match.groupValues[1].trim()
            val body = match.groupValues[2].trim()
            // “下午 15:30” 和链接中的冒号并不是发件人分隔符。
            if ((sender.lastOrNull()?.isDigit() == true && body.take(2).let {
                    it.length == 2 && it.all(Char::isDigit)
                }) || body.startsWith("//") || sender.startsWith("@") ||
                sender in setOf("通知", "提醒", "截止", "时间", "地点", "更正", "改期", "取消", "作业", "回复", "引用")
            ) return null to text
            if (sender.isNotBlank() && body.isNotBlank()) return sender to body
        }
        return null to text
    }
}
