package com.meetingnotes.app.capture

import android.app.Notification
import android.os.Build
import android.service.notification.StatusBarNotification

object NotificationParserAndroid {

    fun fromStatusBar(sbn: StatusBarNotification): RawNotification {
        val notification = sbn.notification
        val extras = notification.extras
        val textLines = extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
            ?.map { it.toString() }
            .orEmpty()
        val messages = mutableListOf<RawMessage>()
        @Suppress("DEPRECATION")
        val parcelables = extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        parcelables?.forEach { item ->
            val message = item as? Notification.MessagingStyle.Message ?: return@forEach
            val sender = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                message.senderPerson?.name?.toString()
            } else {
                @Suppress("DEPRECATION")
                message.sender?.toString()
            }
            messages += RawMessage(
                sender = sender,
                text = message.text?.toString().orEmpty(),
                timestampMs = message.timestamp,
            )
        }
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
        )
    }
}
