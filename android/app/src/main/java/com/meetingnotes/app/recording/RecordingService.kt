package com.meetingnotes.app.recording

import android.Manifest
import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.meetingnotes.app.MainActivity
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.Notifications
import com.meetingnotes.app.R
import com.meetingnotes.app.course.RecordingAutoTitle
import com.meetingnotes.app.data.LocalRecording
import com.meetingnotes.app.data.RecordingTimeline
import com.meetingnotes.app.upload.UploadScheduler
import com.meetingnotes.app.util.formatDuration
import java.io.File
import java.time.ZoneId
import java.util.UUID

class RecordingService : Service() {

    private val signal = SignalMonitor()
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var recordingId = ""
    private var startedAtEpoch = 0L
    private var timeline: RecordingTimelineTracker? = null
    private var lastCheckpointElapsed = 0L
    private var paused = false
    private var title = ""
    private var titleAuto = false
    private var contentType = "auto"
    private var wakeLock: PowerManager.WakeLock? = null

    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            if (recorder != null) {
                val elapsed = elapsedMs()
                val peak = if (paused) null else runCatching { recorder?.maxAmplitude }.getOrNull()
                container.recordingController.tick(elapsed, signal.sample(elapsed, peak))
                if (SystemClock.elapsedRealtime() - lastCheckpointElapsed >= 5_000L) checkpointOrNotice()
                updateNotification()
                handler.postDelayed(this, 1000)
            }
        }
    }

    private val container get() = (application as MeetingApp).container

    private fun elapsedMs(): Long = timeline?.durationMs(SystemClock.elapsedRealtime()) ?: 0L

    private fun localRecording(duration: Long, timing: RecordingTimeline?) = LocalRecording(
        id = recordingId, title = title, contentType = contentType,
        filePath = requireNotNull(outputFile).absolutePath, durationMs = duration,
        createdAtMs = startedAtEpoch, recordingTimeline = timing,
        titleAuto = titleAuto,
    )

    private fun checkpoint() {
        val current = timeline ?: return
        val elapsed = SystemClock.elapsedRealtime()
        val timing = current.checkpoint(System.currentTimeMillis(), elapsed)
        container.recordings.checkpoint(localRecording(current.durationMs(elapsed), timing))
        lastCheckpointElapsed = elapsed
    }

    private fun checkpointOrNotice() {
        runCatching { checkpoint() }.onFailure {
            container.recordingController.setNotice("录音时间信息暂未保存，请检查存储空间")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> if (recorder == null) startRecording(intent)
            ACTION_PAUSE -> if (recorder == null) stopSelf() else pauseRecording()
            ACTION_RESUME -> if (recorder == null) stopSelf() else resumeRecording()
            ACTION_STOP -> stopRecording(cancelled = false)
            ACTION_CANCEL -> stopRecording(cancelled = true)
            else -> if (recorder == null) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startRecording(intent: Intent) {
        if (!container.settings.isPaired) {
            container.recordingController.setError("请先联网登录，再开始录音")
            stopSelf()
            return
        }
        title = intent.getStringExtra(EXTRA_TITLE).orEmpty().trim()
        titleAuto = intent.getBooleanExtra(EXTRA_TITLE_AUTO, false)
        if (title.isBlank()) {
            val snapshot = runCatching { container.semesterLocalStore.readCurrent().snapshot }.getOrNull()
            title = RecordingAutoTitle.titleFor(System.currentTimeMillis(), snapshot?.semester, snapshot?.timezone)
            titleAuto = true
        }
        contentType = intent.getStringExtra(EXTRA_TYPE) ?: "auto"
        recordingId = UUID.randomUUID().toString()
        startedAtEpoch = System.currentTimeMillis()
        timeline = null
        lastCheckpointElapsed = 0L
        paused = false

        val directory = File(filesDir, "recordings").apply { mkdirs() }
        val file = File(directory, "rec_${startedAtEpoch}_${UUID.randomUUID().toString().take(6)}.m4a")
        outputFile = file
        startAsForeground()

        try {
            val newRecorder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(this)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            recorder = newRecorder
            newRecorder.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
                setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
                setAudioSamplingRate(16_000)
                setAudioEncodingBitRate(32_000)
                setAudioChannels(1)
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            // Observe the successful capture start, after prepare/start latency.
            startedAtEpoch = System.currentTimeMillis()
            val captureElapsed = SystemClock.elapsedRealtime()
            timeline = RecordingTimelineTracker(startedAtEpoch, captureElapsed, ZoneId.systemDefault().id,
                container.recordingClock.capture(startedAtEpoch,captureElapsed))
            checkpoint()
            acquireWakeLock()
            container.recordingController.started(title, contentType, startedAtEpoch)
            handler.post(ticker)
        } catch (e: Exception) {
            runCatching { recorder?.release() }
            recorder = null
            timeline = null
            container.recordings.clearActive(recordingId)
            file.delete()
            cleanup()
            container.recordingController.setError("无法开始录音：${e.message ?: "未知错误"}")
            stopForegroundNow()
            stopSelf()
        }
    }

    private fun stopRecording(cancelled: Boolean) {
        val activeRecorder = recorder
        if (activeRecorder == null) {
            stopSelf()
            return
        }
        val endWall = System.currentTimeMillis()
        val endElapsed = SystemClock.elapsedRealtime()
        val duration = timeline?.durationMs(endElapsed) ?: 0L
        val file = outputFile
        var saved = false
        try {
            if (paused) {
                runCatching { activeRecorder.resume() }
                paused = false
            }
            activeRecorder.stop()
            if (!cancelled && file != null && file.length() > 0) {
                val recording = localRecording(duration, timeline?.finish(endWall, endElapsed, interrupted = false))
                container.recordings.add(recording)
                saved = true
                runCatching { UploadScheduler.enqueue(this, recording.id) }.onFailure {
                    container.recordingController.setNotice("录音已保存，稍后重新尝试上传")
                }
            }
        } catch (e: Exception) {
            if (!cancelled) {
                container.recordingController.setError("录音未正常结束，已保留本机文件，请检查后重试")
                if (!saved && file != null && file.length() > 0) {
                    runCatching {
                        val timing = timeline?.checkpoint(endWall, endElapsed)?.copy(interrupted = true)
                        container.recordings.add(localRecording(duration, timing).copy(
                            status = LocalRecording.STATUS_FAILED,
                            error = "录音异常结束，结束时间未知，请检查录音后重试上传",
                        ))
                    }
                }
            }
        } finally {
            runCatching { activeRecorder.release() }
            recorder = null
            timeline = null
            paused = false
            if (cancelled || file?.length() == 0L) {
                file?.delete()
                container.recordings.clearActive(recordingId)
            }
            finishService()
        }
    }

    private fun pauseRecording() {
        val active = recorder ?: return
        if (paused) return
        try {
            active.pause()
        } catch (e: RuntimeException) {
            container.recordingController.setNotice("此设备暂不支持暂停录音，已继续录制")
            return
        }
        timeline?.pause(System.currentTimeMillis(), SystemClock.elapsedRealtime())
        paused = true
        releaseWakeLock()
        checkpointOrNotice()
        container.recordingController.setPaused(true, elapsedMs())
        updateNotification()
    }

    private fun resumeRecording() {
        if (!container.settings.isPaired) {
            container.recordingController.setNotice("登录已失效，请重新联网登录；当前录音可停止并保留")
            return
        }
        val active = recorder ?: return
        if (!paused) return
        try {
            active.resume()
        } catch (e: RuntimeException) {
            container.recordingController.setNotice("恢复录音失败，请停止后重新录制")
            return
        }
        timeline?.resume(System.currentTimeMillis(), SystemClock.elapsedRealtime())
        paused = false
        acquireWakeLock()
        checkpointOrNotice()
        container.recordingController.setPaused(false, elapsedMs())
        updateNotification()
    }

    private fun finishService() {
        handler.removeCallbacks(ticker)
        container.recordingController.finished()
        cleanup()
        stopForegroundNow()
        stopSelf()
    }

    override fun onDestroy() {
        val active = recorder
        if (active != null) {
            val endWall = System.currentTimeMillis()
            val endElapsed = SystemClock.elapsedRealtime()
            val duration = timeline?.durationMs(endElapsed) ?: 0L
            if (paused) {
                runCatching { active.resume() }
                paused = false
            }
            val stopped = runCatching { active.stop() }.isSuccess
            runCatching { active.release() }
            recorder = null
            paused = false
            val file = outputFile
            if (file != null && file.length() > 0) {
                val timing = if (stopped) timeline?.finish(endWall, endElapsed, interrupted = true) else
                    timeline?.checkpoint(endWall, endElapsed)?.copy(interrupted = true)
                val recording = localRecording(duration, timing).copy(
                    status = if (stopped) LocalRecording.STATUS_RECORDED else LocalRecording.STATUS_FAILED,
                    error = if (stopped) "录音被系统中断，已保存到本地" else "录音异常结束，请检查录音后重试上传",
                )
                runCatching {
                    container.recordings.add(recording)
                    if (stopped) UploadScheduler.enqueue(this, recording.id)
                }
            }
            timeline = null
            container.recordingController.finished()
        }
        handler.removeCallbacks(ticker)
        cleanup()
        super.onDestroy()
    }

    private fun startAsForeground() {
        val openApp = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = buildNotification(title, "00:00:00", openApp, stop)
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        } else {
            0
        }
        ServiceCompat.startForeground(this, Notifications.RECORDING_ID, notification, type)
    }

    private fun updateNotification() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val openApp = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            2,
            Intent(this, RecordingService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val elapsed = formatDuration(elapsedMs())
        val warning = !paused && container.recordingController.state.value.noSignal
        val notification = buildNotification(if (warning) "未检测到声音，请检查麦克风" else title,
            elapsed, openApp, stop)
        runCatching {
            NotificationManagerCompat.from(this)
                .notify(Notifications.RECORDING_ID, notification)
        }
    }

    private fun buildNotification(
        titleText: String,
        text: String,
        openApp: PendingIntent,
        stop: PendingIntent,
    ): Notification {
        val toggle = PendingIntent.getService(
            this,
            if (paused) 4 else 3,
            Intent(this, RecordingService::class.java)
                .setAction(if (paused) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, Notifications.CHANNEL_RECORDING)
            .setSmallIcon(R.drawable.ic_mic)
            .setContentTitle(titleText)
            .setContentText(if (paused) "已暂停 · $text" else text)
            .setContentIntent(openApp)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .addAction(0, if (paused) "继续" else "暂停", toggle)
            .addAction(0, "停止", stop)
            .build()
    }

    private fun stopForegroundNow() {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        val power = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MeetingNotes:recording").apply {
            setReferenceCounted(false)
            acquire(6 * 60 * 60 * 1000L)
        }
    }

    private fun releaseWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
    }

    private fun cleanup() {
        handler.removeCallbacks(ticker)
        releaseWakeLock()
    }

    companion object {
        const val ACTION_START = "com.meetingnotes.app.action.START"
        const val ACTION_STOP = "com.meetingnotes.app.action.STOP"
        const val ACTION_CANCEL = "com.meetingnotes.app.action.CANCEL"
        const val ACTION_PAUSE = "com.meetingnotes.app.action.PAUSE"
        const val ACTION_RESUME = "com.meetingnotes.app.action.RESUME"
        const val EXTRA_TITLE = "title"
        const val EXTRA_TITLE_AUTO = "title_auto"
        const val EXTRA_TYPE = "content_type"

        fun start(context: Context, title: String, contentType: String, titleAuto: Boolean = false) {
            val intent = Intent(context, RecordingService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_TITLE, title)
                putExtra(EXTRA_TITLE_AUTO, titleAuto)
                putExtra(EXTRA_TYPE, contentType)
            }
            androidx.core.content.ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_STOP)
            context.startService(intent)
        }

        fun pause(context: Context) {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_PAUSE)
            context.startService(intent)
        }

        fun resume(context: Context) {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_RESUME)
            context.startService(intent)
        }

        fun cancel(context: Context) {
            val intent = Intent(context, RecordingService::class.java).setAction(ACTION_CANCEL)
            context.startService(intent)
        }
    }
}
