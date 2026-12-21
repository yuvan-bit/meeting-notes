package com.meetingnotes.app.data

import kotlinx.serialization.encodeToString
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class ServerClockCalibrationTest {
    private val base = 1_800_000_000_000L
    private val probe = "0123456789abcdef0123456789abcdef"
    private val owner = "9001"
    private val sent = ClockDeviceReading(base, 10_000L, "synthetic-boot")
    private val received = sent.copy(wallTimeMs = base + 200L, elapsedRealtimeMs = 10_200L)
    private val response = ServerClockResponse(1, probe, base + 5_000L, "server_system_wall", false)

    @Test fun responseHasExplicitWireNamesAndUnverifiedClockSource() {
        val wire = Json.encodeToString(response)
        assertTrue(wire.contains("\"probe_id\""))
        assertTrue(wire.contains("\"server_epoch_ms\""))
        assertTrue(wire.contains("\"clock_source\""))
        assertTrue(wire.contains("\"utc_verified\":false"))
        assertEquals(response, Json.decodeFromString<ServerClockResponse>(wire))
    }

    @Test fun responseMustExplicitlySupplyProtocolAndClockTrustFields() {
        listOf("protocol_version", "clock_source", "utc_verified").forEach { missing ->
            val wire = Json.encodeToString(response)
            val original = Json.parseToJsonElement(wire) as kotlinx.serialization.json.JsonObject
            val incomplete = kotlinx.serialization.json.JsonObject(original - missing).toString()
            try {
                Json.decodeFromString<ServerClockResponse>(incomplete)
                fail("Response omitted a required protocol field")
            } catch (_: SerializationException) { }
        }
    }

    @Test fun asymmetricNetworkDelayIsContainedWithoutAssumingHalfTheRtt() {
        val estimate = value(calibration().estimateAt(owner, received))
        assertEquals(base + 5_100L, estimate.serverEpochMs)
        assertEquals(101L, estimate.uncertaintyMs)
        assertEquals(200L, estimate.roundTripMs)
        assertEquals(4_799L, estimate.offsetLowerMs)
        assertEquals(5_001L, estimate.offsetUpperMs)
        assertEquals(received.wallTimeMs, estimate.measuredAtDeviceWallMs)
        assertEquals(0L, estimate.ageMs)
        assertFalse(estimate.utcVerified)
        assertEquals("server_system_wall", estimate.clockSource)
        // A stamp sampled just before response or immediately after request are both covered.
        assertInBounds(base + 5_000L, estimate)
        assertInBounds(base + 5_200L, estimate)
    }

    @Test fun zeroRttStillIncludesMillisecondTimestampRounding() {
        val sample = accepted(ServerClockEstimator.measure(owner, probe, sent, sent, response))
        assertEquals(1L, value(sample.estimateAt(owner, sent)).uncertaintyMs)
    }

    @Test fun toleratedWallDisagreementWidensBothMeasurementBounds() {
        val shifted = received.copy(wallTimeMs = received.wallTimeMs + 100L)
        val sample = accepted(ServerClockEstimator.measure(owner, probe, sent, shifted, response))
        val estimate = value(sample.estimateAt(owner, shifted))
        assertEquals(201L, estimate.uncertaintyMs)
        assertEquals(4_599L, estimate.offsetLowerMs)
        assertEquals(5_001L, estimate.offsetUpperMs)
    }

    @Test fun measurementRejectsChangedBootAndMonotonicRegression() {
        assertMeasureIssue(ClockCalibrationIssue.DEVICE_RESTARTED, received = received.copy(bootSessionId = "other-boot"))
        assertMeasureIssue(ClockCalibrationIssue.MONOTONIC_REGRESSED, received = received.copy(elapsedRealtimeMs = 9_999L))
    }

    @Test fun measurementRejectsSlowRttButAcceptsBoundary() {
        val end = sent.copy(wallTimeMs = base + 3_000L, elapsedRealtimeMs = 13_000L)
        accepted(ServerClockEstimator.measure(owner, probe, sent, end, response))
        assertMeasureIssue(ClockCalibrationIssue.ROUND_TRIP_TOO_LONG,
            received = end.copy(wallTimeMs = base + 3_001L, elapsedRealtimeMs = 13_001L))
    }

    @Test fun forwardAndBackwardWallJumpsDuringMeasurementAreRejected() {
        assertMeasureIssue(ClockCalibrationIssue.DEVICE_CLOCK_CHANGED, received = received.copy(wallTimeMs = base + 301L))
        assertMeasureIssue(ClockCalibrationIssue.DEVICE_CLOCK_CHANGED, received = received.copy(wallTimeMs = base + 99L))
    }

    @Test fun invalidIdentityAndNonpositiveReadingsAreRejected() {
        assertMeasureIssue(ClockCalibrationIssue.INVALID_IDENTITY, owner = " ")
        assertMeasureIssue(ClockCalibrationIssue.INVALID_IDENTITY, sent = sent.copy(bootSessionId = ""))
        assertMeasureIssue(ClockCalibrationIssue.INVALID_READING, sent = sent.copy(wallTimeMs = 0L))
        assertMeasureIssue(ClockCalibrationIssue.INVALID_READING, received = received.copy(elapsedRealtimeMs = -1L))
        assertMeasureIssue(ClockCalibrationIssue.INVALID_READING, response = response.copy(serverEpochMs = 0L))
    }

    @Test fun probesRejectMalformedOrStaleResponses() {
        assertMeasureIssue(ClockCalibrationIssue.INVALID_PROBE, probe = "short")
        assertMeasureIssue(ClockCalibrationIssue.INVALID_PROBE, probe = "a".repeat(65))
        assertMeasureIssue(ClockCalibrationIssue.INVALID_PROBE, response = response.copy(probeId = "含中文01234567890123456789"))
        assertMeasureIssue(ClockCalibrationIssue.PROBE_MISMATCH, response = response.copy(probeId = "1".repeat(32)))
    }

    @Test fun unknownProtocolSourceAndClaimedUtcTrustAreRejected() {
        assertMeasureIssue(ClockCalibrationIssue.UNSUPPORTED_RESPONSE, response = response.copy(protocolVersion = 2))
        assertMeasureIssue(ClockCalibrationIssue.UNSUPPORTED_RESPONSE, response = response.copy(clockSource = "unknown"))
        assertMeasureIssue(ClockCalibrationIssue.UNSUPPORTED_RESPONSE, response = response.copy(utcVerified = true))
    }

    @Test fun estimateUsesMonotonicAgeAndExpandsItsEngineeringAllowance() {
        val now = received.copy(wallTimeMs = received.wallTimeMs + 60_050L, elapsedRealtimeMs = received.elapsedRealtimeMs + 60_000L)
        val estimate = value(calibration().estimateAt(owner, now))
        assertEquals(base + 65_100L, estimate.serverEpochMs)
        assertEquals(161L, estimate.uncertaintyMs)
        assertEquals(60_000L, estimate.ageMs)
        assertEquals(4_689L, estimate.offsetLowerMs)
        assertEquals(5_011L, estimate.offsetUpperMs)
        assertFalse(estimate.utcVerified)
    }

    @Test fun sampleHasFiniteFreshnessAndAcceptsTheExactBoundary() {
        val sample = calibration()
        val boundary = later(ServerClockEstimator.MAX_AGE_MS)
        assertEquals(300_000L, value(sample.estimateAt(owner, boundary)).ageMs)
        assertEstimateIssue(ClockCalibrationIssue.SAMPLE_EXPIRED, sample, reading = later(300_001L))
    }

    @Test fun estimateCannotCrossOwnerServerScopeBootOrHistoricalTime() {
        val sample = calibration()
        assertEstimateIssue(ClockCalibrationIssue.SCOPE_CHANGED, sample, owner = "9002")
        assertEstimateIssue(ClockCalibrationIssue.DEVICE_RESTARTED, sample, reading = received.copy(bootSessionId = "next-boot"))
        assertEstimateIssue(ClockCalibrationIssue.BEFORE_MEASUREMENT, sample, reading = sent)
    }

    @Test fun forwardAndBackwardWallJumpsAfterMeasurementInvalidateUse() {
        val sample = calibration()
        assertEstimateIssue(ClockCalibrationIssue.DEVICE_CLOCK_CHANGED, sample, reading = later(1_000L).copy(wallTimeMs = base + 1_301L))
        assertEstimateIssue(ClockCalibrationIssue.DEVICE_CLOCK_CHANGED, sample, reading = later(1_000L).copy(wallTimeMs = base + 1_099L))
        assertEstimateIssue(ClockCalibrationIssue.INVALID_READING, sample, reading = received.copy(wallTimeMs = 0L))
    }

    @Test fun arithmeticNeverWrapsAtExtremeServerValues() {
        assertMeasureIssue(ClockCalibrationIssue.ARITHMETIC_OVERFLOW, response = response.copy(serverEpochMs = Long.MAX_VALUE))
        val nearLimit = accepted(ServerClockEstimator.measure(owner, probe, sent, received,
            response.copy(serverEpochMs = Long.MAX_VALUE - 1_000L)))
        assertEstimateIssue(ClockCalibrationIssue.ARITHMETIC_OVERFLOW, nearLimit, reading = later(1_000L))
    }

    @Test fun subtractionOverflowInDeviceClockChecksIsRejected() {
        val initial = sent.copy(wallTimeMs = Long.MAX_VALUE)
        val ending = received.copy(wallTimeMs = 1L)
        assertMeasureIssue(ClockCalibrationIssue.ARITHMETIC_OVERFLOW, sent = initial, received = ending)
    }

    private fun calibration() = accepted(ServerClockEstimator.measure(owner, probe, sent, received, response))
    private fun later(age: Long) = received.copy(
        wallTimeMs = received.wallTimeMs + age, elapsedRealtimeMs = received.elapsedRealtimeMs + age,
    )
    private fun accepted(result: ClockMeasurementResult): ServerClockCalibration {
        assertTrue(result.toString(), result is ClockMeasurementResult.Accepted)
        return (result as ClockMeasurementResult.Accepted).calibration
    }
    private fun value(result: ClockEstimateResult): ServerRelativeTime {
        assertTrue(result.toString(), result is ClockEstimateResult.Estimated)
        return (result as ClockEstimateResult.Estimated).value
    }
    private fun assertMeasureIssue(
        issue: ClockCalibrationIssue, owner: String = this.owner, probe: String = this.probe,
        sent: ClockDeviceReading = this.sent, received: ClockDeviceReading = this.received,
        response: ServerClockResponse = this.response,
    ) = assertEquals(ClockMeasurementResult.Rejected(issue), ServerClockEstimator.measure(owner, probe, sent, received, response))
    private fun assertEstimateIssue(
        issue: ClockCalibrationIssue, sample: ServerClockCalibration,
        owner: String = this.owner, reading: ClockDeviceReading = received,
    ) = assertEquals(ClockEstimateResult.Rejected(issue), sample.estimateAt(owner, reading))
    private fun assertInBounds(actualServerMs: Long, estimate: ServerRelativeTime) {
        assertTrue(actualServerMs >= estimate.serverEpochMs - estimate.uncertaintyMs)
        assertTrue(actualServerMs <= estimate.serverEpochMs + estimate.uncertaintyMs)
    }
}
