package com.meetingnotes.app.ui

import com.meetingnotes.app.ui.theme.AdaptiveShape

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.meetingnotes.app.data.ClockEstimateResult
import com.meetingnotes.app.data.ClockMeasurementResult
import com.meetingnotes.app.data.ServerClockCalibration
import com.meetingnotes.app.data.ServerClockSessionChangedException
import com.meetingnotes.app.data.ServerClockTransportException
import com.meetingnotes.app.data.ServerRelativeTime
import com.meetingnotes.app.data.SettingsStore
import com.meetingnotes.app.data.captureServerClockTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Opening is local only; the user requests every network observation explicitly. */
@Composable
internal fun ServerClockDialog(settings: SettingsStore, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val transport = remember(settings) { try { captureServerClockTransport(settings) } catch (_: Exception) { null } }
    var calibration by remember(transport) { mutableStateOf<ServerClockCalibration?>(null) }
    var estimate by remember(transport) { mutableStateOf<ServerRelativeTime?>(null) }
    var busy by remember(transport) { mutableStateOf(false) }
    var halted by remember(transport) { mutableStateOf(transport == null) }
    var message by remember(transport) { mutableStateOf(if (transport == null) "请先连接服务器，再重新进入时间测量。" else "点击测量后，仅向当前服务器请求一次时间读数。") }
    var open by remember(transport) { mutableStateOf(true) }
    var generation by remember(transport) { mutableStateOf(0) }
    var measurementJob by remember(transport) { mutableStateOf<Job?>(null) }

    fun stopOldSession() {
        generation += 1
        calibration = null
        estimate = null
        halted = true
        measurementJob?.cancel()
        message = "账号或服务器连接已变化，旧时间测量已丢弃。请关闭后重新进入。"
    }

    fun refreshLocalEstimate() {
        val current = transport ?: return
        try {
            current.withCurrentSession {
                val sample = calibration
                if (sample != null) when (val result = sample.estimateAt(current.ownerScope, current.currentReading())) {
                    is ClockEstimateResult.Estimated -> estimate = result.value
                    is ClockEstimateResult.Rejected -> {
                        calibration = null
                        estimate = null
                        message = result.reason.userMessage
                    }
                }
            }
        } catch (_: ServerClockSessionChangedException) {
            stopOldSession()
        } catch (_: Exception) {
            calibration = null
            estimate = null
            message = "无法确认设备计时状态，请重新测量。"
        }
    }

    fun measure() {
        val current = transport ?: return
        if (busy || halted || !open) return
        val requestGeneration = ++generation
        busy = true
        calibration = null
        estimate = null
        message = "正在进行一次相对服务器时间测量…"
        measurementJob = scope.launch {
            try {
                val result = current.measure()
                if (!open || generation != requestGeneration || halted) return@launch
                current.withCurrentSession {
                    when (result) {
                        is ClockMeasurementResult.Accepted -> {
                            calibration = result.calibration
                            message = "测量已完成；以下区间仅相对服务器系统时间。"
                        }
                        is ClockMeasurementResult.Rejected -> message = result.reason.userMessage
                    }
                    refreshLocalEstimate()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: ServerClockSessionChangedException) {
                if (open) stopOldSession()
            } catch (error: ServerClockTransportException) {
                if (open && generation == requestGeneration && !halted) {
                    try {
                        current.withCurrentSession {
                            message = error.message.orEmpty()
                            if (error.statusCode in setOf(401, 403)) halted = true
                        }
                    } catch (_: ServerClockSessionChangedException) { stopOldSession() }
                }
            } catch (_: Exception) {
                if (open && generation == requestGeneration && !halted) message = "时间测量未完成，请检查连接后重试。"
            } finally {
                if (open) busy = false
            }
        }
    }

    fun dismiss() {
        open = false
        generation += 1
        measurementJob?.cancel()
        calibration = null
        estimate = null
        onDismiss()
    }

    DisposableEffect(transport) { onDispose { open = false; generation += 1; measurementJob?.cancel() } }
    LaunchedEffect(transport) {
        while (isActive && open && !halted) {
            refreshLocalEstimate()
            delay(1_000L)
        }
    }

    val shown = estimate
    AlertDialog(
        onDismissRequest = ::dismiss,
        title = { Text("与服务器的时间差") },
        text = {
            Column(
                Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("仅估算设备与当前服务器系统时钟的差值。服务器的 UTC 准确性尚未验证。", style = MaterialTheme.typography.bodyMedium)
                Text("这是一次测量，不会调整设备时间，也不会改写已保存的录音或课表。", style = MaterialTheme.typography.bodySmall)
                if (busy) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                    Text("正在测量…", style = MaterialTheme.typography.bodySmall)
                }
                Text(message, style = MaterialTheme.typography.bodySmall)
                if (shown != null && !halted) {
                    Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = AdaptiveShape(RoundedCornerShape(18.dp))) {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                            Text("服务器 − 设备", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text("${signedClockMs(shown.offsetLowerMs)} 至 ${signedClockMs(shown.offsetUpperMs)} ms",
                                style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onPrimaryContainer)
                            Text("正数表示服务器较快，负数表示设备较快。", style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onPrimaryContainer)
                        }
                    }
                    Text("往返耗时：${shown.roundTripMs} ms\n相对估计余量：±${shown.uncertaintyMs} ms", style = MaterialTheme.typography.bodySmall)
                    Text("设备测量时刻：${clockMeasurementLabel(shown.measuredAtDeviceWallMs)}\n读数年龄：${shown.ageMs / 1_000L} 秒 · 最多有效 5 分钟", style = MaterialTheme.typography.bodySmall)
                    Text("余量包含本次网络延迟及工程漂移余量，不包含服务器自身相对真实 UTC 的误差。关窗后丢弃。", style = MaterialTheme.typography.bodySmall)
                }
                Text("网络往返超过 3 秒、设备跳时、启动会话或连接变化时，本次测量会失效。", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = ::dismiss) { Text(if (busy) "取消并关闭" else "关闭") } },
        dismissButton = { TextButton(onClick = ::measure, enabled = !busy && !halted) { Text(if (shown == null) "开始测量" else "重新测量") } },
    )
}

private fun signedClockMs(value: Long): String = if (value >= 0L) "+$value" else value.toString()

private fun clockMeasurementLabel(epochMs: Long): String = try {
    DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss z", Locale.getDefault()).withZone(ZoneId.systemDefault())
        .format(Instant.ofEpochMilli(epochMs))
} catch (_: Exception) { "设备原始毫秒值 $epochMs" }
