package com.meetingnotes.app

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.meetingnotes.app.data.ApiClient
import com.meetingnotes.app.data.DailyBriefing
import com.meetingnotes.app.data.DailyBriefingStore
import com.meetingnotes.app.data.formatBriefingDateLabel
import com.meetingnotes.app.data.NoteCache
import com.meetingnotes.app.data.RecordingStore
import com.meetingnotes.app.data.SettingsStore
import com.meetingnotes.app.data.TodoStore
import com.meetingnotes.app.data.AtomicSemesterPublicationPersistence
import com.meetingnotes.app.data.AtomicPersonalSyncPersistence
import com.meetingnotes.app.data.SemesterPublicationStore
import com.meetingnotes.app.data.SemesterPublicationStoreException
import com.meetingnotes.app.data.PersonalSyncStore
import com.meetingnotes.app.data.chat.CaptureBuffer
import com.meetingnotes.app.data.chat.ChatSourceStore
import com.meetingnotes.app.course.AtomicSemesterSnapshotStorage
import com.meetingnotes.app.course.SemesterLocalStore
import com.meetingnotes.app.course.SemesterPublicationController
import com.meetingnotes.app.course.SettingsSemesterOwnerAccess
import com.meetingnotes.app.course.AtomicRecordingCourseAssociationStorage
import com.meetingnotes.app.course.RecordingCourseAssociationStore
import com.meetingnotes.app.notify.DailyBriefingScheduler
import com.meetingnotes.app.notify.DailyDigestScheduler
import com.meetingnotes.app.personal.AtomicPersonalProfileStorage
import com.meetingnotes.app.personal.PersonalProfileStore
import com.meetingnotes.app.personal.SettingsPersonalProfileOwnerAccess
import com.meetingnotes.app.personal.PersonalProfileSyncController
import com.meetingnotes.app.recording.RecordingController
import com.meetingnotes.app.sync.ChatMaintenanceScheduler
import com.meetingnotes.app.sync.TodoPushListener
import com.meetingnotes.app.sync.SemesterPublicationScheduler
import com.meetingnotes.app.update.UpdateController
import com.meetingnotes.app.capture.LocalCheckWorker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

class AppContainer(context: Context) {
    private val publicationContext = context.applicationContext
    private val publicationFactoryLock = Any()
    private var cachedSemesterPublicationStore: SemesterPublicationStore? = null
    private val profileSyncFactoryLock = Any()
    private var cachedPersonalProfileSyncStore: PersonalSyncStore? = null
    val settings = SettingsStore(context)
    val accountIdentity = com.meetingnotes.app.personal.AccountIdentityHistory(context) { settings.localDataOwnerScope }
    internal val personalProfiles = PersonalProfileStore(
        AtomicPersonalProfileStorage(context.filesDir), SettingsPersonalProfileOwnerAccess(settings),
    )
    internal val semesterLocalStore = SemesterLocalStore(
        AtomicSemesterSnapshotStorage(context.filesDir), SettingsSemesterOwnerAccess(settings),
    )
    internal val recordingCourseAssociations = RecordingCourseAssociationStore(
        AtomicRecordingCourseAssociationStorage(context.filesDir),
        SettingsSemesterOwnerAccess(settings), semesterLocalStore,
    )
    val api = ApiClient(settings)
    val dailyBriefingStore = DailyBriefingStore(context, settings)
    val recordingClock = com.meetingnotes.app.data.RecordingClock(settings)
    val recordings = RecordingStore(context)
    val noteCache = NoteCache(context)
    val recordingController = RecordingController()
    val updates = UpdateController(context, api, settings)
    val chatSources = ChatSourceStore(context, settings)
    val captureBuffer = CaptureBuffer(context)
    val todoStore = TodoStore(context)

    /**
     * Call on Dispatchers.IO from the dialog or recovery worker. Queue construction
     * reads only its independent file and never migrates local timetable data.
     * Lock order is settings -> factory -> store; every dialog keeps its own captured
     * session while sharing one Store/engine mutex for this file for the process.
     */
    internal fun semesterPublicationController(): SemesterPublicationController = synchronized(settings) {
        val transport = api.semesterPublicationTransport()
        transport.requireCurrentSession()
        val store = synchronized(publicationFactoryLock) {
            val cached = cachedSemesterPublicationStore
            if (cached != null) {
                if (cached.ownerScope != transport.ownerScope) throw SemesterPublicationStoreException()
                cached
            } else {
                SemesterPublicationStore(
                    AtomicSemesterPublicationPersistence(File(publicationContext.filesDir, "semester-publication-outbox.json")),
                    transport.ownerScope,
                ).also { cachedSemesterPublicationStore = it }
            }
        }
        // Never evict or reopen a cached Store after an uncertain write. Its failure
        // remains visible until process restart, preventing a second mutex/old writer.
            SemesterPublicationController(store, semesterLocalStore, transport,
                onPendingSaved = { SemesterPublicationScheduler.schedule(publicationContext) })
    }

    /** Manual profile sync only. No worker or automatic dialog-open request is registered. */
    internal fun personalProfileSyncController(): PersonalProfileSyncController = synchronized(settings) {
        val transport = api.personalSyncTransport()
        transport.requireCurrentSession()
        val store = synchronized(profileSyncFactoryLock) {
            val cached = cachedPersonalProfileSyncStore
            if (cached != null) {
                if (cached.ownerScope != transport.ownerScope) throw IllegalStateException("同步资料归属不符")
                cached
            } else {
                PersonalSyncStore(
                    AtomicPersonalSyncPersistence(File(publicationContext.filesDir, "personal-profile-sync-outbox.json")),
                    transport.ownerScope,
                ).also { cachedPersonalProfileSyncStore = it }
            }
        }
        PersonalProfileSyncController(personalProfiles, store, transport)
    }
}

class MeetingApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        Notifications.createChannels(this)
        com.meetingnotes.app.personal.Reminders.start(this)
        CoroutineScope(Dispatchers.IO).launch { runCatching { RecordingAutoTitleSync.run(container) } }
        if (container.settings.isPaired) {
            CoroutineScope(Dispatchers.IO).launch { container.recordingClock.refresh() }
            CoroutineScope(Dispatchers.IO).launch { LocalCheckWorker.checkNow(this@MeetingApp) }
            if (!BuildConfig.COURSE_UI_PREVIEW && !BuildConfig.PORTAL_UI_PREVIEW) {
                SemesterPublicationScheduler.schedule(this)
            }
        }
        ChatMaintenanceScheduler.schedule(this)
        if (container.settings.digestEnabled) {
            DailyDigestScheduler.schedule(this)
        }
        if (container.settings.briefingEnabled) {
            DailyBriefingScheduler.schedule(this, container.settings.briefingTimeMinutes)
        } else {
            DailyBriefingScheduler.cancel(this)
        }
        TodoPushListener.start(this)
    }
}

object Notifications {
    const val CHANNEL_RECORDING = "recording"
    const val CHANNEL_UPLOAD = "upload"
    const val CHANNEL_DIGEST = "todo_digest"
    const val CHANNEL_TODO_PUSH = "todo_push"
    const val CHANNEL_BRIEFING = "daily_briefing"
    const val OPEN_BRIEFING = "com.meetingnotes.app.OPEN_BRIEFING"
    const val RECORDING_ID = 1001
    const val UPLOAD_ID = 1002
    const val STATUS_ID = 1003
    const val DIGEST_ID = 1004
    const val BRIEFING_ID = 1005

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
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(
                CHANNEL_BRIEFING,
                NotificationManagerCompat.IMPORTANCE_DEFAULT,
            )
                .setName("每日简报")
                .setDescription("每天推送 AI 汇总的新闻简报")
                .build()
        )
    }

    fun briefing(context: Context, briefing: DailyBriefing): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val body = buildString {
            append(briefing.overview)
            briefing.keyPoints.take(3).forEach { point ->
                if (point.isNotBlank()) append("\n· ").append(point)
            }
        }
        val pending = briefingOpen(context)
        val notification = NotificationCompat.Builder(context, CHANNEL_BRIEFING)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle("每日简报 · ${formatBriefingDateLabel(briefing.date)}")
            .setContentText(briefing.headline.ifBlank { briefing.overview })
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()
        return runCatching {
            NotificationManagerCompat.from(context).notify(BRIEFING_ID, notification)
            true
        }.getOrDefault(false)
    }

    fun briefingOpen(context: Context): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).setAction(OPEN_BRIEFING)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(
            context, 1221, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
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
