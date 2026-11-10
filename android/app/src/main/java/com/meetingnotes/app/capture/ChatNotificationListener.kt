package com.meetingnotes.app.capture

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.sync.ChatMaintenanceScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ChatNotificationListener : NotificationListenerService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onListenerConnected() {
        super.onListenerConnected()
        val app = applicationContext as? MeetingApp ?: return
        CaptureUploadScheduler.enqueue(this)
        ChatHealthReporter.reportThrottled(this)
        ChatMaintenanceScheduler.schedule(this)
        scope.launch {
            runCatching {
                app.container.chatSources.sync(app.container.api)
            }
        }
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        ChatHealthReporter.reportThrottled(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val notification = sbn ?: return
        val app = applicationContext as? MeetingApp ?: return
        val container = app.container
        if (!container.settings.chatCaptureEnabled || !container.settings.isPaired) return
        if (NotificationParser.appForPackage(
                notification.packageName,
                container.settings.extraPackages,
            ) == null
        ) {
            return
        }
        val raw = NotificationParserAndroid.fromStatusBar(notification)
        val result = NotificationParser.parse(
            raw,
            container.chatSources.snapshot(),
            container.settings.extraPackages,
        )
        if (result.hiddenDetail) {
            container.captureBuffer.markHidden()
            ChatHealthReporter.reportThrottled(this)
            return
        }
        if (result.messages.isEmpty()) return
        val added = container.captureBuffer.add(result.messages)
        if (added > 0) {
            CaptureUploadScheduler.enqueue(this)
            ChatHealthReporter.reportThrottled(this)
        }
    }
}
