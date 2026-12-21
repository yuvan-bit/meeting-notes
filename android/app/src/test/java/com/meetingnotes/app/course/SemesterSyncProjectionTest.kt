package com.meetingnotes.app.course

import com.meetingnotes.app.data.PersonalSyncOperation
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemesterSyncProjectionTest {
    private fun lesson(date: String = "2026-12-14", title: String = "合成课程") =
        Lesson(title, date, "08:10", "08:55", "合成教室", "合成教师", 1)

    private fun snapshot(
        rows: List<Lesson> = listOf(lesson()),
        periods: List<SchoolPeriod> = emptyList(),
        timezone: String = "Asia/Shanghai",
        monday: String = "2026-12-14",
    ) = SemesterSnapshot(
        version = 1,
        semesterId = "stable-term",
        title = "合成学期",
        timezone = timezone,
        semester = Semester(2, monday, 2, rows, periods),
        rowIds = rows.indices.map { SemesterRowIds("stable-course-" + it, "stable-lesson-" + it) },
    )

    private fun success(snapshot: SemesterSnapshot): List<SemesterSyncCandidate> {
        val result = SemesterSyncProjection.project(snapshot)
        assertTrue("Expected successful projection, got " + result, result is SemesterSyncProjectionResult.Success)
        return (result as SemesterSyncProjectionResult.Success).items
    }

    private fun failure(snapshot: SemesterSnapshot): List<SemesterSyncIssue> {
        val result = SemesterSyncProjection.project(snapshot)
        assertTrue("Expected an all-or-nothing failure", result is SemesterSyncProjectionResult.Failure)
        return (result as SemesterSyncProjectionResult.Failure).issues
    }

    private fun hasIssue(issues: List<SemesterSyncIssue>, rowIndex: Int?, field: String, code: SemesterSyncIssueCode) =
        assertTrue("Missing structural issue " + code, issues.contains(SemesterSyncIssue(rowIndex, field, code)))

    @Test
    fun ordersParentsBeforeChildrenAndUsesEachStableIdentityWithoutGroupingTitles() {
        val source = snapshot(listOf(lesson(), lesson("2026-12-15")))
        val items = success(source)

        assertEquals(listOf("semester", "course", "course", "lesson", "lesson"), items.map { it.kind })
        assertEquals(listOf("stable-term", "stable-course-0", "stable-course-1", "stable-lesson-0", "stable-lesson-1"), items.map { it.objectId })
        assertEquals(JsonPrimitive("stable-term"), items[1].data["semester_id"])
        assertEquals(JsonPrimitive("stable-term"), items[4].data["semester_id"])
        assertEquals(JsonPrimitive("stable-course-0"), items[3].data["course_id"])
        assertEquals(JsonPrimitive("stable-course-1"), items[4].data["course_id"])
        items.forEachIndexed { index, item ->
            // The candidates can be placed in a future confirmed operation without transport extras.
            PersonalSyncOperation("synthetic-op-" + index, item.objectId, item.kind,
                baseRevision = 0, data = item.data).validate()
        }
    }

    @Test
    fun usesExplicitSchoolTimezoneAndKeepsLocalDateAndWeekWhenUtcDayDiffers() {
        val row = lesson().copy(start = "00:10", end = "00:55")
        val item = success(snapshot(listOf(row))).last()

        assertEquals(JsonPrimitive("2026-12-13T16:10:00Z"), item.data["started_at"])
        assertEquals(JsonPrimitive("2026-12-13T16:55:00Z"), item.data["ended_at"])
        assertEquals(JsonPrimitive("2026-12-14"), item.data["date"])
        assertEquals(JsonPrimitive(1), item.data["week"])
        assertEquals(JsonPrimitive("Asia/Shanghai"), item.data["timezone"])
        val kathmandu = success(snapshot(timezone = "Asia/Kathmandu")).last()
        assertEquals(JsonPrimitive("2026-12-14T02:25:00Z"), kathmandu.data["started_at"])
    }

    @Test
    fun explicitClocksWinOverConflictingSchoolPeriodsAndKeepSectionMetadata() {
        val row = lesson().copy(start = "10:00", end = "11:00", periodStart = 1, periodEnd = 1)
        val item = success(snapshot(listOf(row), listOf(SchoolPeriod("08:10", "08:55")))).last()

        assertEquals(JsonPrimitive("2026-12-14T02:00:00Z"), item.data["started_at"])
        assertEquals(JsonPrimitive("2026-12-14T03:00:00Z"), item.data["ended_at"])
        assertEquals(JsonPrimitive(1), item.data["period_start"])
        assertEquals(JsonPrimitive(1), item.data["period_end"])
    }

    @Test
    fun sectionOnlyRowsNeverGainUtcEvenWhenPeriodsCouldResolveThem() {
        val row = lesson().copy(start = "", end = "", periodStart = 1, periodEnd = 2)
        for (periods in listOf(emptyList(), listOf(SchoolPeriod("08:10", "08:55"), SchoolPeriod("09:05", "09:50")))) {
            val source = snapshot(listOf(row), periods)
            val original = Json.encodeToString(source)
            val items = success(source)
            val projected = items.last().data

            assertEquals(JsonNull, projected["started_at"])
            assertEquals(JsonNull, projected["ended_at"])
            assertEquals(JsonPrimitive(1), projected["period_start"])
            assertEquals(JsonPrimitive(2), projected["period_end"])
            assertEquals(JsonPrimitive("Asia/Shanghai"), projected["timezone"])
            assertEquals(Json.encodeToString(source), original)
            assertEquals(periods.size, (items.first().data["periods"] as JsonArray).size)
        }
    }

    @Test
    fun semesterAlwaysCarriesPeriodsIncludingAnExplicitEmptyArray() {
        val empty = success(snapshot()).first().data
        assertTrue(empty.containsKey("periods"))
        assertEquals(JsonArray(emptyList()), empty["periods"])
        val periods = listOf(SchoolPeriod("08:10", "08:55"), SchoolPeriod("08:55", "09:40"))
        val scheduled = success(snapshot(periods = periods)).first().data["periods"] as JsonArray
        assertEquals(JsonPrimitive("08:10"), scheduled[0].jsonObject["start"])
        assertEquals(JsonPrimitive("09:40"), scheduled[1].jsonObject["end"])
        assertEquals(setOf("start", "end"), scheduled[0].jsonObject.keys)
    }

    @Test
    fun rejectsDstGapAtEitherEndpointWithoutShiftingClock() {
        val rows = listOf(
            lesson("2026-03-08").copy(start = "02:10", end = "03:10") to "start",
            lesson("2026-03-08").copy(start = "01:10", end = "02:10") to "end",
        )
        for ((row, endpoint) in rows) {
            val source = snapshot(listOf(row), timezone = "America/New_York", monday = "2026-03-02")
            hasIssue(failure(source), 0, endpoint, SemesterSyncIssueCode.DST_GAP)
            assertEquals(row, source.semester.rows.single())
        }
    }

    @Test
    fun rejectsDstOverlapAtEitherEndpointWithoutChoosingAnOffset() {
        val rows = listOf(
            lesson("2026-11-01").copy(start = "01:10", end = "02:10") to "start",
            lesson("2026-11-01").copy(start = "00:30", end = "01:30") to "end",
        )
        for ((row, endpoint) in rows) {
            hasIssue(failure(snapshot(listOf(row), timezone = "America/New_York", monday = "2026-10-26")),
                0, endpoint, SemesterSyncIssueCode.DST_OVERLAP)
        }
    }

    @Test
    fun unambiguousEndpointsCanSpanADstTransitionWithTheActualDuration() {
        val spring = lesson("2026-03-08").copy(start = "01:30", end = "03:30")
        val springData = success(snapshot(listOf(spring), timezone = "America/New_York", monday = "2026-03-02")).last().data
        assertEquals(JsonPrimitive("2026-03-08T06:30:00Z"), springData["started_at"])
        assertEquals(JsonPrimitive("2026-03-08T07:30:00Z"), springData["ended_at"])
        val autumn = lesson("2026-11-01").copy(start = "00:30", end = "02:30")
        val autumnData = success(snapshot(listOf(autumn), timezone = "America/New_York", monday = "2026-10-26")).last().data
        assertEquals(JsonPrimitive("2026-11-01T04:30:00Z"), autumnData["started_at"])
        assertEquals(JsonPrimitive("2026-11-01T07:30:00Z"), autumnData["ended_at"])
    }

    @Test
    fun timezoneIsRequiredAndNeverFallsBackToMachineOrAFixedOffset() {
        for (timezone in listOf("", "+08:00", "GMT+08:00", "localtime", "Unknown/School")) {
            hasIssue(failure(snapshot(timezone = timezone)), null, "timezone", SemesterSyncIssueCode.INVALID_TIMEZONE)
        }
    }

    @Test
    fun utcEndpointsOutsideBackendYearRangeAreIssuesRatherThanUploadCandidates() {
        val lower = snapshot(listOf(lesson("0001-01-01").copy(start = "00:10", end = "00:55")),
            timezone = "Asia/Shanghai", monday = "0001-01-01")
        val upper = snapshot(listOf(lesson("9999-12-31").copy(start = "23:10", end = "23:55")),
            timezone = "America/New_York", monday = "9999-12-27")
        for (source in listOf(lower, upper)) {
            val issues = failure(source)
            hasIssue(issues, 0, "start", SemesterSyncIssueCode.UTC_OUT_OF_RANGE)
            hasIssue(issues, 0, "end", SemesterSyncIssueCode.UTC_OUT_OF_RANGE)
        }
    }

    @Test
    fun acceptsBackendTextBoundariesAndPreservesValuesIncludingWhitespace() {
        val row = lesson(title = "课".repeat(200)).copy(teacher = "师".repeat(100), location = "室".repeat(200))
        val source = snapshot(listOf(row)).copy(title = "学".repeat(200))
        val items = success(source)
        assertEquals(JsonPrimitive(source.title), items[0].data["title"])
        assertEquals(JsonPrimitive(row.title), items[1].data["title"])
        assertEquals(JsonPrimitive(row.teacher), items[1].data["teacher"])
        assertEquals(JsonPrimitive(row.location), items[2].data["location"])
        val spaced = lesson(title = "  合成课程  ").copy(teacher = " 教师 ", location = " 教室 ")
        val raw = success(snapshot(listOf(spaced)))
        assertEquals(JsonPrimitive(spaced.title), raw[1].data["title"])
        assertEquals(JsonPrimitive(spaced.teacher), raw[1].data["teacher"])
        assertEquals(JsonPrimitive(spaced.location), raw[2].data["location"])
    }

    @Test
    fun countsUnicodeCodePointsLikeBackendRatherThanUtf16Units() {
        val symbol = "\uD83D\uDCDA"
        val row = lesson(title = symbol.repeat(200)).copy(teacher = symbol.repeat(100), location = symbol.repeat(200))
        val items = success(snapshot(listOf(row)))
        assertEquals(JsonPrimitive(row.title), items[1].data["title"])
        assertEquals(JsonPrimitive(row.teacher), items[1].data["teacher"])
        assertEquals(JsonPrimitive(row.location), items[2].data["location"])
    }

    @Test
    fun overlongFieldsFailWithCoordinatesAndKeepTheEntireOriginalValue() {
        val original = lesson()
        val cases = listOf(
            original.copy(title = "课".repeat(201)) to "title",
            original.copy(teacher = "师".repeat(101)) to "teacher",
            original.copy(location = "室".repeat(201)) to "location",
        )
        for ((row, field) in cases) {
            val source = snapshot(listOf(row))
            val before = Json.encodeToString(source)
            hasIssue(failure(source), 0, field, SemesterSyncIssueCode.TEXT_TOO_LONG)
            assertEquals(before, Json.encodeToString(source))
        }
        val source = snapshot().copy(title = "学".repeat(201))
        hasIssue(failure(source), null, "title", SemesterSyncIssueCode.TEXT_TOO_LONG)
        assertEquals(201, source.title.length)
    }

    @Test
    fun oneInvalidRowReturnsNoPartialCandidateCollectionAndIssuesHaveNoPrivateText() {
        val privateMarker = "synthetic-private-marker"
        val invalid = lesson("2026-12-15").copy(teacher = privateMarker.repeat(10))
        val source = snapshot(listOf(lesson(), invalid))
        val result = SemesterSyncProjection.project(source)

        assertTrue(result is SemesterSyncProjectionResult.Failure)
        val issues = (result as SemesterSyncProjectionResult.Failure).issues
        hasIssue(issues, 1, "teacher", SemesterSyncIssueCode.TEXT_TOO_LONG)
        assertFalse(result.toString().contains(privateMarker))
        assertFalse(result.toString().contains("stable-course"))
        assertEquals(invalid, source.semester.rows[1])
    }

    @Test
    fun enforcesUtf8ObjectLimitAndDoesNotReturnTruncatedData() {
        val source = snapshot().copy(title = "学".repeat(12_000))
        val issues = failure(source)

        hasIssue(issues, null, "data", SemesterSyncIssueCode.PAYLOAD_TOO_LARGE)
        hasIssue(issues, null, "title", SemesterSyncIssueCode.TEXT_TOO_LONG)
        assertEquals(12_000, source.title.length)
        assertTrue(success(snapshot()).all { it.data.toString().toByteArray(Charsets.UTF_8).size <= 32 * 1024 })
    }

    @Test
    fun unknownClocksRequireAValidSectionPairAndPartialClocksCannotUsePeriodsAsFallback() {
        val unknown = lesson().copy(start = "", end = "")
        hasIssue(failure(snapshot(listOf(unknown))), 0, "start/end", SemesterSyncIssueCode.MISSING_TIME)
        val partial = unknown.copy(end = "08:55", periodStart = 1, periodEnd = 1)
        hasIssue(failure(snapshot(listOf(partial), listOf(SchoolPeriod("08:10", "08:55")))),
            0, "start", SemesterSyncIssueCode.INVALID_CLOCK)
        for (row in listOf(
            unknown.copy(periodStart = 1), unknown.copy(periodStart = 0, periodEnd = 1),
            unknown.copy(periodStart = 2, periodEnd = 1), unknown.copy(periodStart = 1, periodEnd = 31),
        )) {
            hasIssue(failure(snapshot(listOf(row))), 0, "period_start/period_end", SemesterSyncIssueCode.INVALID_PERIOD_RANGE)
        }
    }

    @Test
    fun sameDayRangeDoesNotGuessNextDayAndRejectsEqualOrInvalidClock() {
        hasIssue(failure(snapshot(listOf(lesson().copy(start = "23:00", end = "01:00")))),
            0, "start/end", SemesterSyncIssueCode.UNSUPPORTED_CROSS_DAY)
        hasIssue(failure(snapshot(listOf(lesson().copy(start = "08:10", end = "08:10")))),
            0, "start/end", SemesterSyncIssueCode.INVALID_TIME_RANGE)
        for (start in listOf("8:10", "24:00", "08:60", "08:10:00", "０８:１０")) {
            hasIssue(failure(snapshot(listOf(lesson().copy(start = start)))), 0, "start", SemesterSyncIssueCode.INVALID_CLOCK)
        }
    }

    @Test
    fun reportsBadDatesAndWeekRelationshipsWithoutRepairingThem() {
        for (date in listOf("2026-02-30", "2026-1-01", "0000-12-14")) {
            hasIssue(failure(snapshot(listOf(lesson(date)))), 0, "date", SemesterSyncIssueCode.INVALID_DATE)
        }
        hasIssue(failure(snapshot(listOf(lesson("2026-12-21")))), 0, "week", SemesterSyncIssueCode.DATE_WEEK_MISMATCH)
        hasIssue(failure(snapshot(listOf(lesson().copy(week = 0)))), 0, "week", SemesterSyncIssueCode.INVALID_WEEKS)
        hasIssue(failure(snapshot().copy(semester = snapshot().semester.copy(monday = "2026-12-15"))),
            null, "monday", SemesterSyncIssueCode.INVALID_DATE)
    }

    @Test
    fun badIdentityMappingsFailWithoutGeneratingReplacementIds() {
        val source = snapshot(listOf(lesson(), lesson("2026-12-15")))
        hasIssue(failure(source.copy(rowIds = emptyList())), null, "rowIds", SemesterSyncIssueCode.ROW_ID_COUNT_MISMATCH)
        hasIssue(failure(source.copy(semesterId = "invalid id")), null, "semesterId", SemesterSyncIssueCode.INVALID_ID)
        val duplicate = source.copy(rowIds = listOf(source.rowIds[0], source.rowIds[1].copy(courseId = source.rowIds[0].courseId)))
        hasIssue(failure(duplicate), 1, "courseId", SemesterSyncIssueCode.DUPLICATE_ID)
        hasIssue(failure(source.copy(version = 9)), null, "version", SemesterSyncIssueCode.INVALID_VERSION)
    }

    @Test
    fun periodLimitsOrderingAndClockSyntaxMatchBackendRules() {
        val thirty = (0 until 30).map { SchoolPeriod("00:" + (it * 2).toString().padStart(2, '0'),
            "00:" + (it * 2 + 1).toString().padStart(2, '0')) }
        assertEquals(30, (success(snapshot(periods = thirty)).first().data["periods"] as JsonArray).size)
        hasIssue(failure(snapshot(periods = thirty + SchoolPeriod("01:00", "01:01"))),
            null, "periods", SemesterSyncIssueCode.TOO_MANY_PERIODS)
        for (periods in listOf(
            listOf(SchoolPeriod("8:10", "08:55")),
            listOf(SchoolPeriod("08:10", "08:10")),
            listOf(SchoolPeriod("08:10", "09:00"), SchoolPeriod("08:59", "09:45")),
        )) {
            assertTrue(failure(snapshot(periods = periods)).any { it.code == SemesterSyncIssueCode.INVALID_PERIOD })
        }
    }

    @Test
    fun oldVersionOneTimedRowsRemainSupportedWithoutAddingSections() {
        val source = snapshot().let { it.copy(semester = it.semester.copy(version = 1)) }
        val data = success(source).last().data
        assertEquals(JsonNull, data["period_start"])
        assertEquals(JsonNull, data["period_end"])
        assertEquals(JsonPrimitive("2026-12-14T00:10:00Z"), data["started_at"])
        val invalid = source.copy(semester = source.semester.copy(rows = listOf(lesson().copy(periodStart = 1, periodEnd = 1))))
        hasIssue(failure(invalid), 0, "period_start/period_end", SemesterSyncIssueCode.INVALID_PERIOD_RANGE)
    }
}
