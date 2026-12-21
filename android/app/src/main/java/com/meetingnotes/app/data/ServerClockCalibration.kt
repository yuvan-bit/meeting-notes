package com.meetingnotes.app.data

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlin.math.abs

@Serializable
data class ServerClockResponse(
    @SerialName("protocol_version") val protocolVersion: Int,
    @SerialName("probe_id") val probeId: String,
    @SerialName("server_epoch_ms") val serverEpochMs: Long,
    @SerialName("clock_source") val clockSource: String,
    @SerialName("utc_verified") val utcVerified: Boolean,
)

/** Capture wall and monotonic readings together; bootSessionId must change after every reboot. */
data class ClockDeviceReading(
    val wallTimeMs: Long,
    val elapsedRealtimeMs: Long,
    val bootSessionId: String,
)

enum class ClockCalibrationIssue(val userMessage: String) {
    INVALID_IDENTITY("无法确认此次测量的账号或设备启动会话"),
    INVALID_PROBE("时间测量标识格式无效，请重新测量"),
    PROBE_MISMATCH("服务器回执与此次测量不匹配，请重新测量"),
    UNSUPPORTED_RESPONSE("服务器尚未提供受支持的相对时间测量"),
    INVALID_READING("设备或服务器时间读数无效"),
    DEVICE_RESTARTED("设备启动会话已变化，请重新测量"),
    MONOTONIC_REGRESSED("设备计时发生倒退，请重新测量"),
    ROUND_TRIP_TOO_LONG("此次网络往返过慢，请重新测量"),
    DEVICE_CLOCK_CHANGED("设备时间在测量后发生变化，请重新测量"),
    SCOPE_CHANGED("账号或服务器已变化，请重新测量"),
    SAMPLE_EXPIRED("此次时间测量已过期，请重新测量"),
    BEFORE_MEASUREMENT("此次测量不能用于推算更早的时间"),
    ARITHMETIC_OVERFLOW("时间读数超出可计算范围"),
}

sealed class ClockMeasurementResult {
    data class Accepted(val calibration: ServerClockCalibration) : ClockMeasurementResult()
    data class Rejected(val reason: ClockCalibrationIssue) : ClockMeasurementResult()
}

sealed class ClockEstimateResult {
    data class Estimated(val value: ServerRelativeTime) : ClockEstimateResult()
    data class Rejected(val reason: ClockCalibrationIssue) : ClockEstimateResult()
}

/**
 * A bounded engineering estimate relative to the sampled server system clock.
 * uncertaintyMs excludes any unknown error of that clock relative to true UTC.
 */
data class ServerRelativeTime(
    val serverEpochMs: Long,
    val uncertaintyMs: Long,
    val measuredAtDeviceWallMs: Long,
    val ageMs: Long,
    val roundTripMs: Long,
    val offsetLowerMs: Long,
    val offsetUpperMs: Long,
    val clockSource: String = "server_system_wall",
    val utcVerified: Boolean = false,
)

/** In-memory sample only: never persisted or applied to historical recording timestamps. */
class ServerClockCalibration private constructor(
    private val ownerScope: String,
    private val received: ClockDeviceReading,
    private val serverLowerAtReceiveMs: Long,
    private val serverUpperAtReceiveMs: Long,
    val roundTripMs: Long,
) {
    fun estimateAt(ownerScope: String, reading: ClockDeviceReading): ClockEstimateResult {
        if (ownerScope != this.ownerScope) return rejected(ClockCalibrationIssue.SCOPE_CHANGED)
        if (reading.bootSessionId != received.bootSessionId) return rejected(ClockCalibrationIssue.DEVICE_RESTARTED)
        if (!reading.valid()) return rejected(ClockCalibrationIssue.INVALID_READING)
        if (reading.elapsedRealtimeMs < received.elapsedRealtimeMs) return rejected(ClockCalibrationIssue.BEFORE_MEASUREMENT)
        return try {
            val age = Math.subtractExact(reading.elapsedRealtimeMs, received.elapsedRealtimeMs)
            if (age > ServerClockEstimator.MAX_AGE_MS) return rejected(ClockCalibrationIssue.SAMPLE_EXPIRED)
            val wallElapsed = Math.subtractExact(reading.wallTimeMs, received.wallTimeMs)
            val wallDeviation = checkedDistance(wallElapsed, age)
            if (wallDeviation > ServerClockEstimator.MAX_WALL_DEVIATION_MS) {
                return rejected(ClockCalibrationIssue.DEVICE_CLOCK_CHANGED)
            }
            // A 1 ms/s drift allowance is an engineering freshness policy, not a UTC guarantee.
            val drift = (age + 999L) / 1_000L
            val lower = Math.subtractExact(Math.addExact(serverLowerAtReceiveMs, age), drift)
            val upper = Math.addExact(Math.addExact(serverUpperAtReceiveMs, age), drift)
            val width = Math.subtractExact(upper, lower)
            val center = Math.addExact(lower, width / 2L)
            ClockEstimateResult.Estimated(ServerRelativeTime(
                serverEpochMs = center,
                uncertaintyMs = width / 2L + width % 2L,
                measuredAtDeviceWallMs = received.wallTimeMs,
                ageMs = age,
                roundTripMs = roundTripMs,
                offsetLowerMs = Math.subtractExact(lower, reading.wallTimeMs),
                offsetUpperMs = Math.subtractExact(upper, reading.wallTimeMs),
            ))
        } catch (_: ArithmeticException) {
            rejected(ClockCalibrationIssue.ARITHMETIC_OVERFLOW)
        }
    }

    private fun rejected(reason: ClockCalibrationIssue) = ClockEstimateResult.Rejected(reason)

    companion object {
        internal fun create(
            ownerScope: String, received: ClockDeviceReading, lower: Long, upper: Long, roundTripMs: Long,
        ) = ServerClockCalibration(ownerScope, received, lower, upper, roundTripMs)
    }
}

object ServerClockEstimator {
    const val MAX_ROUND_TRIP_MS = 3_000L
    const val MAX_WALL_DEVIATION_MS = 100L
    const val MAX_AGE_MS = 300_000L
    private val probePattern = Regex("[A-Za-z0-9_-]{16,64}")

    fun measure(
        ownerScope: String,
        expectedProbeId: String,
        sent: ClockDeviceReading,
        received: ClockDeviceReading,
        response: ServerClockResponse,
    ): ClockMeasurementResult {
        if (ownerScope.isBlank() || sent.bootSessionId.isBlank() || received.bootSessionId.isBlank()) {
            return rejected(ClockCalibrationIssue.INVALID_IDENTITY)
        }
        if (!probePattern.matches(expectedProbeId) || !probePattern.matches(response.probeId)) {
            return rejected(ClockCalibrationIssue.INVALID_PROBE)
        }
        if (response.probeId != expectedProbeId) return rejected(ClockCalibrationIssue.PROBE_MISMATCH)
        if (response.protocolVersion != 1 || response.clockSource != "server_system_wall" || response.utcVerified) {
            return rejected(ClockCalibrationIssue.UNSUPPORTED_RESPONSE)
        }
        if (!sent.valid() || !received.valid() || response.serverEpochMs <= 0L) {
            return rejected(ClockCalibrationIssue.INVALID_READING)
        }
        if (sent.bootSessionId != received.bootSessionId) return rejected(ClockCalibrationIssue.DEVICE_RESTARTED)
        if (received.elapsedRealtimeMs < sent.elapsedRealtimeMs) return rejected(ClockCalibrationIssue.MONOTONIC_REGRESSED)
        return try {
            val rtt = Math.subtractExact(received.elapsedRealtimeMs, sent.elapsedRealtimeMs)
            if (rtt > MAX_ROUND_TRIP_MS) return rejected(ClockCalibrationIssue.ROUND_TRIP_TOO_LONG)
            val wallElapsed = Math.subtractExact(received.wallTimeMs, sent.wallTimeMs)
            val wallDeviation = checkedDistance(wallElapsed, rtt)
            if (wallDeviation > MAX_WALL_DEVIATION_MS) return rejected(ClockCalibrationIssue.DEVICE_CLOCK_CHANGED)
            // The timestamp was sampled between send and receive. Monotonic RTT includes
            // authentication, server work and transport; asymmetric paths need no guess.
            // 1 ms covers timestamp truncation; observed wall disagreement widens both ends.
            val padding = Math.addExact(1L, wallDeviation)
            val lower = Math.subtractExact(response.serverEpochMs, padding)
            val upper = Math.addExact(Math.addExact(response.serverEpochMs, rtt), padding)
            ClockMeasurementResult.Accepted(ServerClockCalibration.create(ownerScope, received, lower, upper, rtt))
        } catch (_: ArithmeticException) {
            rejected(ClockCalibrationIssue.ARITHMETIC_OVERFLOW)
        }
    }

    private fun rejected(reason: ClockCalibrationIssue) = ClockMeasurementResult.Rejected(reason)
}

private fun ClockDeviceReading.valid() = wallTimeMs > 0L && elapsedRealtimeMs >= 0L && bootSessionId.isNotBlank()

private fun checkedDistance(left: Long, right: Long): Long {
    val difference = Math.subtractExact(left, right)
    if (difference == Long.MIN_VALUE) throw ArithmeticException("Clock distance overflow")
    return abs(difference)
}
