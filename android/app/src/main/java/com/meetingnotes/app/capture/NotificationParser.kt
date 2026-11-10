package com.meetingnotes.app.capture

import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.data.chat.ChatSourceItem
import com.meetingnotes.app.data.chat.ChatText
import java.time.Instant
import java.util.UUID

data class RawMessage(
    val sender: String?,
    val text: String,
    val timestampMs: Long?,
)

data class RawNotification(
    val packageName: String,
    val key: String,
    val postTime: Long,
    val whenTime: Long,
    val title: String?,
    val text: String?,
    val bigText: String?,
    val textLines: List<String>,
    val conversationTitle: String?,
    val subText: String?,
    val isGroupSummary: Boolean,
    val messages: List<RawMessage>,
)

data class ParseResult(
    val messages: List<CapturedMessage>,
    val hiddenDetail: Boolean,
    val ignored: String?,
)

object NotificationParser {

    const val WECHAT_PACKAGE = "com.tencent.mm"
    const val WECOM_PACKAGE = "com.tencent.wework"
    const val MAX_TEXT_CHARS = 4000

    fun appForPackage(packageName: String, extraPackages: List<String>): String? =
        when (packageName) {
            WECHAT_PACKAGE -> "wechat"
            WECOM_PACKAGE -> "wecom"
            else -> when {
                extraPackages.any { it == ChatText.normalize(packageName) } -> "wechat"
                else -> null
            }
        }

    fun parse(
        raw: RawNotification,
        sources: List<ChatSourceItem>,
        extraPackages: List<String> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
    ): ParseResult {
        val app = appForPackage(raw.packageName, extraPackages)
            ?: return ParseResult(emptyList(), false, "package_ignored")
        val conversation = ChatText.normalize(
            raw.conversationTitle?.takeIf { it.isNotBlank() }
                ?: raw.title.orEmpty()
        )
        if (conversation.isBlank()) {
            return ParseResult(emptyList(), false, "empty_title")
        }
        val source = sources.firstOrNull { item ->
            item.enabled && item.app == app &&
                (ChatText.key(item.title) == ChatText.key(conversation) ||
                    item.aliases.any { ChatText.key(it) == ChatText.key(conversation) })
        } ?: return ParseResult(emptyList(), false, "source_not_whitelisted")

        if (raw.isGroupSummary && raw.messages.isEmpty()) {
            return ParseResult(emptyList(), false, "group_summary")
        }

        val candidates = mutableListOf<Triple<String?, String, Long?>>()
        var highFidelity = false
        if (raw.messages.isNotEmpty()) {
            highFidelity = true
            raw.messages.forEach { message ->
                val text = ChatText.normalize(message.text)
                if (text.isNotBlank()) {
                    candidates += Triple(message.sender, text, message.timestampMs)
                }
            }
        } else {
            val lines = when {
                raw.textLines.isNotEmpty() -> raw.textLines
                !raw.bigText.isNullOrBlank() -> raw.bigText.lineSequence().toList()
                else -> listOf(raw.text.orEmpty())
            }
            if (lines.size > 1 || !raw.bigText.isNullOrBlank()) highFidelity = true
            lines.forEach { line ->
                val normalized = ChatText.normalize(line)
                if (normalized.isBlank()) return@forEach
                val (sender, body) = ChatText.stripSender(normalized)
                candidates += Triple(sender, body, null)
            }
        }

        var hidden = false
        val seen = mutableSetOf<String>()
        val messages = mutableListOf<CapturedMessage>()
        for ((sender, text, timestamp) in candidates) {
            if (ChatText.isHiddenDetail(text)) {
                hidden = true
                continue
            }
            val hash = ChatText.hash(text)
            if (!seen.add(hash)) continue
            val truncated = text.length > MAX_TEXT_CHARS
            val body = if (truncated) text.take(MAX_TEXT_CHARS) else text
            val candidateTs = timestamp?.takeIf { it > 0 }
                ?: raw.whenTime.takeIf { it > 0 }
                ?: raw.postTime.takeIf { it > 0 }
            val timestampMs = candidateTs ?: nowMs
            val postedSource = if (candidateTs == null) "approx" else "notification"
            var fidelity = if (highFidelity) "high" else "medium"
            if (truncated || sender.isNullOrBlank()) fidelity = "low"
            messages += CapturedMessage(
                clientMsgId = UUID.randomUUID().toString(),
                app = app,
                title = source.title,
                aliases = source.aliases,
                sender = sender?.takeIf { it.isNotBlank() },
                text = body,
                postedAt = Instant.ofEpochMilli(timestampMs).toString(),
                postedAtSource = postedSource,
                capturedAt = Instant.ofEpochMilli(nowMs).toString(),
                captureMethod = "notification",
                fidelity = fidelity,
                possiblyTruncated = truncated,
                contentHash = hash,
                packageName = raw.packageName,
            )
        }
        if (messages.isEmpty() && hidden) {
            return ParseResult(emptyList(), true, "hidden_detail")
        }
        return ParseResult(
            messages,
            false,
            if (messages.isEmpty()) "no_text" else null,
        )
    }

}
