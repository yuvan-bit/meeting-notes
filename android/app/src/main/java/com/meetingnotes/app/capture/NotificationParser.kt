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
    val imageUri: String? = null,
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
    val history: List<RawMessage> = emptyList(),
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
    private val unreadCount = Regex("""^\[\d+\s*条(?:新)?消息\]\s*|\s*\(\d+\s*条(?:新)?消息\)$""")

    /** A notification-wide image cannot be assigned after older/hidden siblings were filtered. */
    internal fun canUseBigPicture(raw: RawNotification, accepted: List<CapturedMessage>): Boolean {
        if (accepted.size != 1 || raw.isGroupSummary) return false
        if (raw.messages.isNotEmpty()) return raw.messages.size == 1
        val visible = when {
            raw.textLines.any { it.isNotBlank() } -> raw.textLines
            !raw.bigText.isNullOrBlank() -> raw.bigText.lineSequence().toList()
            else -> listOf(raw.text.orEmpty())
        }.filter { it.isNotBlank() }
        return visible.size == 1 && !unreadCount.containsMatchIn(
            raw.conversationTitle?.takeIf { it.isNotBlank() } ?: raw.title.orEmpty()
        )
    }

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
        enabledSinceMs: Long = 0,
        allowStableSourceIds: Boolean = true,
    ): ParseResult {
        if (raw.postTime < enabledSinceMs) {
            return ParseResult(emptyList(), false, "before_capture_enabled")
        }
        val app = appForPackage(raw.packageName, extraPackages)
            ?: return ParseResult(emptyList(), false, "package_ignored")
        val conversation = ChatText.normalize(
            raw.conversationTitle?.takeIf { it.isNotBlank() }
                ?: raw.title.orEmpty()
        )
        if (conversation.isBlank()) {
            return ParseResult(emptyList(), false, "empty_title")
        }
        fun matching(title: String): List<ChatSourceItem> {
            val key = ChatText.key(title)
            return sources.filter { item ->
                item.provider == "android_notifications" && item.app == app && (ChatText.key(item.title) == key || item.aliases.any { ChatText.key(it) == key })
            }
        }
        // Exact entries, including disabled ones, take precedence over a decorated title.
        val source = matching(conversation).ifEmpty {
            val plain = unreadCount.replace(conversation, "")
            if (plain.isBlank() || plain == conversation) emptyList() else matching(plain)
        }.singleOrNull()?.takeIf { it.enabled }
            ?: return ParseResult(emptyList(), false, "source_not_whitelisted")

        if (raw.isGroupSummary && raw.messages.isEmpty() && raw.textLines.isEmpty() &&
            raw.bigText.isNullOrBlank()
        ) {
            return ParseResult(emptyList(), false, "group_summary")
        }

        val structured = raw.messages.filter { it.text.isNotBlank() || it.imageUri != null }
        val current = structured.ifEmpty {
            val lines = when {
                raw.textLines.any { it.isNotBlank() } -> raw.textLines
                !raw.bigText.isNullOrBlank() -> raw.bigText.lineSequence().toList()
                else -> listOf(raw.text.orEmpty())
            }
            lines.filter { it.isNotBlank() }.map { line ->
                val (sender, body) = ChatText.stripSender(line)
                RawMessage(sender, body, null)
            }.distinct()
        }

        // Only accept timestamped context attached to this same conversation. A missing
        // sender may be our own reply. Never turn hidden previews into a history scan.
        val history = if (structured.any { !ChatText.isHiddenDetail(it.text) } && !raw.isGroupSummary) {
            val newest = minOf(nowMs, raw.postTime, structured.mapNotNull { it.timestampMs }.filter { it > 0 }.minOrNull() ?: nowMs)
            raw.history.filter { old ->
                val stamp = old.timestampMs ?: return@filter false
                stamp > 0 && stamp in enabledSinceMs..newest &&
                    !old.sender.isNullOrBlank() && !ChatText.isHiddenDetail(old.text) && old !in structured
            }.sortedBy { it.timestampMs }
        } else emptyList()
        val candidates = history + current
        val highFidelity = structured.isNotEmpty() || current.size > 1 || !raw.bigText.isNullOrBlank()
        var hidden = false
        val occurrences = mutableMapOf<String, Int>()
        val messages = mutableListOf<CapturedMessage>()
        for (candidate in candidates) {
            val timestamp = candidate.timestampMs?.takeIf { it > 0 }
            if (timestamp != null && timestamp < enabledSinceMs) continue
            val sender = candidate.sender?.trim()?.takeIf { it.isNotEmpty() }
            val text = ChatText.normalize(candidate.text).ifBlank { if (candidate.imageUri != null) "[图片]" else "" }
            if (ChatText.isHiddenDetail(text)) {
                hidden = true
                continue
            }
            val hash = ChatText.hash(text)
            val truncated = text.length > MAX_TEXT_CHARS
            val body = if (truncated) text.take(MAX_TEXT_CHARS).trimEnd { it.isHighSurrogate() } else text
            val candidateTs = timestamp
                ?: raw.postTime.takeIf { it > 0 }
                ?: raw.whenTime.takeIf { it > 0 }
            val timestampMs = candidateTs ?: nowMs
            val fingerprint = (listOf(raw.packageName, raw.key, source.title, timestampMs, sender, text) +
                listOfNotNull(candidate.imageUri))
                .joinToString("\u0000")
            val ordinal = occurrences.getOrDefault(fingerprint, 0)
            occurrences[fingerprint] = ordinal + 1
            val id = UUID.nameUUIDFromBytes("$ordinal\u0000$fingerprint".toByteArray()).toString()
            val postedSource = if (candidateTs == null) "approx" else "notification"
            var fidelity = if (highFidelity) "high" else "medium"
            if (truncated || sender.isNullOrBlank()) fidelity = "low"
            messages += CapturedMessage(
                clientMsgId = id,
                app = app,
                title = source.title,
                aliases = source.aliases,
                sender = sender?.take(200),
                text = body,
                postedAt = Instant.ofEpochMilli(timestampMs).toString(),
                postedAtSource = postedSource,
                capturedAt = Instant.ofEpochMilli(nowMs).toString(),
                captureMethod = "notification",
                fidelity = fidelity,
                possiblyTruncated = truncated,
                contentHash = hash,
                packageName = raw.packageName,
                // Local temporary whitelist entries never identify a server profile source.
                // Remote entries are selected from the user's synced/created whitelist and
                // the canonical title is uploaded, so the server resolves the same source.
                stableSourceId = source.id.takeIf { allowStableSourceIds && it.startsWith("sr_") },
            )
        }
        if (messages.isEmpty() && hidden) {
            return ParseResult(emptyList(), true, "hidden_detail")
        }
        return ParseResult(
            messages,
            hidden,
            if (messages.isEmpty()) "no_text" else null,
        )
    }

}
