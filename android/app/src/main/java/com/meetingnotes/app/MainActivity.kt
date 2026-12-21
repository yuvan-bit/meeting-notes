package com.meetingnotes.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.meetingnotes.app.capture.CaptureUploadScheduler
import com.meetingnotes.app.course.CourseUiPreviewScreen
import com.meetingnotes.app.course.AcademicPortalDialog
import com.meetingnotes.app.data.LocalRecording
import com.meetingnotes.app.notify.DailyBriefingScheduler
import com.meetingnotes.app.notify.DailyDigestScheduler
import com.meetingnotes.app.sync.ChatMaintenanceScheduler
import com.meetingnotes.app.sync.TodoSyncScheduler
import com.meetingnotes.app.sync.SemesterPublicationScheduler
import com.meetingnotes.app.ui.AppRoot
import com.meetingnotes.app.ui.theme.MeetingTheme
import com.meetingnotes.app.data.UiStyle
import com.meetingnotes.app.upload.UploadScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private var lastWarmupMs = 0L
    private val taskLink = androidx.compose.runtime.mutableStateOf<String?>(null)
    private val openBriefing = androidx.compose.runtime.mutableStateOf(false)
    private val courseScenario = androidx.compose.runtime.mutableStateOf("week")

    private fun receiveTask(intent: android.content.Intent?) {
        if (intent?.action == com.meetingnotes.app.personal.Reminders.OPEN) {
            taskLink.value = intent.data?.lastPathSegment.orEmpty()
            intent.action = android.content.Intent.ACTION_MAIN
        } else if (intent?.action == Notifications.OPEN_BRIEFING) {
            openBriefing.value = true
            intent.action = android.content.Intent.ACTION_MAIN
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        receiveTask(intent)
        if (BuildConfig.COURSE_UI_PREVIEW) courseScenario.value = intent.getStringExtra("course_preview_scenario") ?: "week"
    }
    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receiveTask(intent)
        if (BuildConfig.COURSE_UI_PREVIEW) courseScenario.value = intent?.getStringExtra("course_preview_scenario") ?: "week"
        enableEdgeToEdge()
        setContent {
            val settings = (application as MeetingApp).container.settings
            val uiStyle by settings.uiStyleState.collectAsState()
            MeetingTheme(cutaway = uiStyle == UiStyle.CUTAWAY) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    if (BuildConfig.PORTAL_UI_PREVIEW) {
                        AcademicPortalDialog(onClose = { finish() }, onTable = { _, _ -> })
                    } else if (BuildConfig.COURSE_UI_PREVIEW) {
                        androidx.compose.runtime.key(courseScenario.value) { CourseUiPreviewScreen(courseScenario.value) }
                    } else {
                        AppRoot(taskLink.value, openBriefing.value) {
                            taskLink.value = null
                            openBriefing.value = false
                        }
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        if (BuildConfig.COURSE_UI_PREVIEW || BuildConfig.PORTAL_UI_PREVIEW) return
        val container = (application as MeetingApp).container
        container.recordings.items.value
            .filter {
                it.status == LocalRecording.STATUS_RECORDED ||
                    it.status == LocalRecording.STATUS_UPLOADING
            }
            .forEach { recording ->
                UploadScheduler.enqueue(
                    this,
                    recording.id,
                    replace = recording.status == LocalRecording.STATUS_RECORDED,
                )
            }
        ChatMaintenanceScheduler.schedule(this)
        if (container.settings.digestEnabled) {
            DailyDigestScheduler.schedule(this)
        } else {
            DailyDigestScheduler.cancel(this)
        }
        if (container.settings.briefingEnabled) {
            DailyBriefingScheduler.schedule(this, container.settings.briefingTimeMinutes)
        } else {
            DailyBriefingScheduler.cancel(this)
        }
        if (container.settings.isPaired) {
            lifecycleScope.launch(Dispatchers.IO) { com.meetingnotes.app.personal.Reminders.reconcile(applicationContext, true) }
            CaptureUploadScheduler.enqueue(this)
            TodoSyncScheduler.enqueue(this)
            SemesterPublicationScheduler.schedule(this)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        val now = System.currentTimeMillis()
        if (container.settings.isPaired && now - lastWarmupMs > 60_000) {
            lastWarmupMs = now
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { container.api.me() }
            }
        }
    }
}
