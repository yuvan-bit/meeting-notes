package com.meetingnotes.app

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.meetingnotes.app.data.ApiClient
import com.meetingnotes.app.data.NoteCache
import com.meetingnotes.app.data.RecordingStore
import com.meetingnotes.app.data.SettingsStore
import com.meetingnotes.app.data.TodoStore
import com.meetingnotes.app.data.chat.CaptureBuffer
import com.meetingnotes.app.data.chat.ChatSourceStore
import com.meetingnotes.app.notify.DailyDigestScheduler
import com.meetingnotes.app.recording.RecordingController
import com.meetingnotes.app.sync.ChatMaintenanceScheduler
import com.meetingnotes.app.sync.TodoPushListener
import com.meetingnotes.app.update.UpdateController
import com.meetingnotes.app.capture.LocalCheckWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class AppContainer(context: Context) {
    val settings = SettingsStore(context)
    val api = ApiClient(settings)
    val recordings = RecordingStore(context)
    val noteCache = NoteCache(context)
    val recordingController = RecordingController()
    val updates = UpdateController(context, api, settings)
    val chatSources = ChatSourceStore(context, settings)
    val captureBuffer = CaptureBuffer(context)
    val todoStore = TodoStore(context)
}

class MeetingApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannels(this)
        com.meetingnotes.app.personal.Reminders.start(this)
        if (container.settings.isPaired) {
            CoroutineScope(Dispatchers.IO).launch { LocalCheckWorker.checkNow(this@MeetingApp) }
        }
        ChatMaintenanceScheduler.schedule(this)
        if (container.settings.digestEnabled) {
            DailyDigestScheduler.schedule(this)
        }
        TodoPushListener.start(this)
    }
}

object Notifications {
    const val CHANNEL_RECORDING = "recording"
    const val CHANNEL_UPLOAD = "upload"
    const val CHANNEL_DIGEST = "todo_digest"
    const val CHANNEL_TODO_PUSH = "todo_push"
    const val RECORDING_ID = 1001
    const val UPLOAD_ID = 1002
    const val STATUS_ID = 1003
    const val DIGEST_ID = 1004

    fun createChannels(context: Context) {
        val manager = NotificationManagerCompat.from(context)
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_RECORDING, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("录音")
                .setDescription("录音进行中的常驻通知")
                .build()
        )
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_UPLOAD, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("上传")
                .setDescription("录音上传与同步状态")
                .build()
        )
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(
                CHANNEL_DIGEST,
                NotificationManagerCompat.IMPORTANCE_DEFAULT,
            )
                .setName("待办摘要")
                .setDescription("每日待办提醒")
                .build()
        )
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(
                CHANNEL_TODO_PUSH,
                NotificationManagerCompat.IMPORTANCE_DEFAULT,
            )
                .setName("待办更新")
                .setDescription("手机和电脑识别出的个人待办")
                .build()
        )
    }

    fun todoDigest(context: Context, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val pending = com.meetingnotes.app.personal.Reminders.open(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_DIGEST)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("今日待办")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setContentIntent(pending)
            .build()
        runCatching {
            NotificationManagerCompat.from(context).notify(DIGEST_ID, notification)
        }
    }

    fun uploadStatus(context: Context, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val notification = NotificationCompat.Builder(context, CHANNEL_UPLOAD)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(false)
            .setAutoCancel(true)
            .build()
        runCatching {
            NotificationManagerCompat.from(context)
                .notify(STATUS_ID, notification)
        }
    }
}
