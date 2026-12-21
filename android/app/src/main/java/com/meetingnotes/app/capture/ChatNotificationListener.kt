package com.meetingnotes.app.capture

import android.content.ComponentName
import android.app.Notification
import android.graphics.Bitmap
import android.net.Uri
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.chat.CaptureBuffer
import com.meetingnotes.app.data.chat.ChatText
import com.meetingnotes.app.data.chat.NotificationWindow
import com.meetingnotes.app.sync.ChatMaintenanceScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class ChatNotificationListener : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        connected.value = true
        retry?.cancel()
        val app = applicationContext as? MeetingApp ?: return
        val container = app.container
        captureScope.launch { LocalCheckWorker.checkNow(app) }
        ChatHealthReporter.reportThrottled(app)
        ChatMaintenanceScheduler.schedule(app)
        if (!container.settings.chatCaptureEnabled || !container.settings.isPaired) return
        // Only replay currently visible notifications inside the user's opt-in period.
        runCatching { activeNotifications }.onFailure { container.captureBuffer.markFailure() }
            .getOrNull().orEmpty().sortedBy { it.postTime }.forEach { onNotificationPosted(it) }
        scope.launch { runCatching { container.chatSources.sync(container.api) } }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        connected.value = false
        val app = applicationContext as? MeetingApp ?: return
        ChatHealthReporter.reportThrottled(app)
        retry?.cancel()
        retry = scope.launch {
            for (wait in listOf(1_000L, 5_000L, 30_000L)) {
                delay(wait)
                if (!app.container.settings.chatCaptureEnabled || !app.container.settings.isPaired ||
                    !ChatHealthReporter.isNotificationAccessEnabled(app)) break
                runCatching { requestRebind(ComponentName(app, ChatNotificationListener::class.java)) }
                    .onFailure { app.container.captureBuffer.markFailure() }
            }
        }
    }

    override fun onDestroy() {
        connected.value = false
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        val app = applicationContext as? MeetingApp ?: return
        val container = app.container
        val settings = container.settings
        if (!settings.chatCaptureEnabled || !settings.isPaired) return
        val extras = settings.extraPackages
        if (NotificationParser.appForPackage(notification.packageName, extras) == null) return
        val since = settings.chatCaptureEnabledSinceMs
        val received = System.currentTimeMillis()
        val buffer = container.captureBuffer
        captureScope.launch {
            if (!settings.chatCaptureEnabled || settings.chatCaptureEnabledSinceMs != since || !settings.isPaired) return@launch
            val raw = runCatching { NotificationParserAndroid.fromStatusBar(notification) }
                .getOrElse { buffer.markFailure(); return@launch }
            val result = runCatching {
                NotificationParser.parse(
                    raw,
                    container.chatSources.snapshot(), extras, received,
                    maxOf(since, received - CaptureBuffer.TTL_MS),
                    allowStableSourceIds = container.chatSources.hasFreshRemoteSnapshot(received),
                )
            }.getOrElse { buffer.markFailure(); return@launch }
            if (result.messages.isEmpty()) {
                buffer.markIgnored(result.ignored)
                return@launch
            }
            if (result.hiddenDetail) buffer.markIgnored("hidden_detail")
            val captured = result.messages.flatMap { message ->
                if (!Regex("^(?:\\[图片\\]|\\[Image\\]|图片)$", RegexOption.IGNORE_CASE).matches(message.text.trim())) {
                    return@flatMap listOf(message)
                }
                // Only data attached to the accepted, allowlisted message is considered.
                // Large icons are often contact avatars and must never be treated as content.
                val image = raw.messages.singleOrNull { entry ->
                    entry.imageUri != null && entry.sender == message.sender &&
                        (entry.timestampMs == null || entry.timestampMs <= 0 ||
                            runCatching { java.time.Instant.ofEpochMilli(entry.timestampMs).toString() == message.postedAt }.getOrDefault(false))
                }?.imageUri
                val recognized = try {
                    when {
                        image != null -> recognizeChatImage(app, Uri.parse(image))
                        NotificationParser.canUseBigPicture(raw, result.messages) -> {
                            @Suppress("DEPRECATION")
                            val picture = notification.notification.extras.getParcelable<Bitmap>(Notification.EXTRA_PICTURE)
                            picture?.let { recognizeChatBitmap(app, it) }
                        }
                        else -> null
                    }
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                if (recognized == null) {
                    buffer.markIgnored("hidden_detail")
                    listOf(message)
                } else ocrMessages(message, recognized.rows, recognized.confidence)
            }
            val window = if (raw.messages.isEmpty() && raw.postTime > 0) {
                NotificationWindow(ChatText.hash(raw.key + "\u0000" + result.messages.first().title), raw.postTime)
            } else null
            if (!settings.isPaired || !settings.chatCaptureEnabled || settings.chatCaptureEnabledSinceMs != since) return@launch
            val fresh = runCatching { buffer.accept(captured, window, settings.deviceKind != "capture") }
                .getOrElse { return@launch }
            if (fresh.isEmpty()) return@launch
            LocalCheckWorker.checkNow(app)
            ChatHealthReporter.reportThrottled(app)
        }
    }

    companion object {
        val connected = kotlinx.coroutines.flow.MutableStateFlow(false)
        private var retry: Job? = null
        // Keep notification updates in arrival order even when the listener reconnects.
        private val captureScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    }
}
