package com.meetingnotes.app.capture

import android.app.Notification
import android.os.Build
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat

object NotificationParserAndroid {

    fun fromStatusBar(sbn: StatusBarNotification): RawNotification {
        val notification = sbn.notification
        val extras = notification.extras
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.map { it.toString() }
            .orEmpty()
        // EXTRA_MESSAGES 是一组 Bundle。旧系统及第三方通知保留 AndroidX 回退。
        fun entriesFor(key: String) = if (Build.VERSION.SDK_INT >= 30) runCatching {
            @Suppress("DEPRECATION")
            val entries = extras.getParcelableArray(key)
            Notification.MessagingStyle.Message.getMessagesFromBundleArray(entries ?: emptyArray()).map {
                RawMessage(it.senderPerson?.name?.toString(), it.text?.toString().orEmpty(), it.timestamp,
                    it.dataUri?.takeIf { uri -> it.dataMimeType?.startsWith("image/") == true && uri.scheme == "content" }?.toString())
            }
        }.getOrNull() else null
        val messages = entriesFor(Notification.EXTRA_MESSAGES)?.takeIf { it.isNotEmpty() } ?: runCatching {
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notification)
                ?.messages.orEmpty().map {
                    RawMessage(it.person?.name?.toString(), it.text?.toString().orEmpty(), it.timestamp,
                        it.dataUri?.takeIf { uri -> it.dataMimeType?.startsWith("image/") == true && uri.scheme == "content" }?.toString())
                }
        }.getOrDefault(emptyList())
        return RawNotification(
            packageName = sbn.packageName,
            key = sbn.key,
            postTime = sbn.postTime,
            whenTime = notification.`when`,
            title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
            bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString(),
            textLines = textLines,
            conversationTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)
                ?.toString(),
            subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString(),
            isGroupSummary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            messages = messages,
            history = entriesFor(Notification.EXTRA_HISTORIC_MESSAGES).orEmpty(),
        )
    }
}
