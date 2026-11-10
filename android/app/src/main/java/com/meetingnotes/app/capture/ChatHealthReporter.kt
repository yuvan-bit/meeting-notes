package com.meetingnotes.app.capture

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.PowerManager
import androidx.core.app.NotificationManagerCompat
import com.meetingnotes.app.MeetingApp
import com.meetingnotes.app.data.chat.DeviceHealthReport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

object ChatHealthReporter {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile
    private var lastReportAt = 0L

    fun reportThrottled(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastReportAt < 60_000) return
        lastReportAt = now
        scope.launch {
            runCatching { reportNow(context) }
        }
    }

    suspend fun reportNow(context: Context) {
        val app = context.applicationContext as? MeetingApp ?: return
        val container = app.container
        if (!container.settings.isPaired) return
        val power = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val batteryOptimized = power?.let {
            !it.isIgnoringBatteryOptimizations(context.packageName)
        }
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE)
            as? ConnectivityManager
        val network = connectivity?.activeNetwork
        val capabilities = network?.let { connectivity.getNetworkCapabilities(it) }
        val vpn = capabilities?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        val listener = NotificationManagerCompat
            .getEnabledListenerPackages(context)
            .contains(context.packageName)
        val buffer = container.captureBuffer.state.value
        runCatching {
            container.api.reportDeviceHealth(
                DeviceHealthReport(
                    notificationAccess = listener,
                    accessibilityEnabled = false,
                    batteryOptimized = batteryOptimized,
                    tailscaleConnected = vpn,
                    pendingUploads = buffer.items.size,
                    lastCaptureAt = buffer.lastCaptureAt,
                    note = container.settings.deviceKind,
                )
            )
        }
    }

    fun isNotificationAccessEnabled(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context)
            .contains(context.packageName)
}
