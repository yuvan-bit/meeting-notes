package com.meetingnotes.app.course

import com.meetingnotes.app.data.PersonalSyncItem
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemesterSyncImportTest {
    private fun lesson(date: String = "2026-12-14", title: String = "合成课程") =
        Lesson(title, date, "08:10", "08:55", "合成教室", "合成教师", 1)

    private fun snapshot(rows: List<Lesson> = listOf(lesson()), periods: List<SchoolPeriod> = emptyList(),
        timezone: String = "Asia/Shanghai", monday: String = "2026-12-14") = SemesterSnapshot(
        1, "stable-term", "合成学期", timezone, Semester(2, monday, 2, rows, periods),
        rows.indices.map { SemesterRowIds("stable-course-" + it, "stable-lesson-" + it) },
    )

    private fun candidates(snapshot: SemesterSnapshot = snapshot()): List<SemesterSyncCandidate> =
        (SemesterSyncProjection.project(snapshot) as SemesterSyncProjectionResult.Success).items

    private fun List<SemesterSyncCandidate>.change(kind: String, key: String, value: JsonElement?, ordinal: Int = 0): List<SemesterSyncCandidate> {
        val selected = filter { it.kind == kind }[ordinal]
        return map { item ->
            if (item != selected) item else item.copy(data = JsonObject(item.data.toMutableMap().apply {
                if (value == null) remove(key) else put(key, value)
            }))
        }
    }

    private fun success(items: List<SemesterSyncCandidate>, target: String = "stable-term"): SemesterSnapshot {
        val result = SemesterSyncImport.projectCandidates(items, target)
        assertTrue("Expected successful import, got " + result, result is SemesterSyncImportResult.Success)
        return (result as SemesterSyncImportResult.Success).snapshot
    }

    private fun failure(items: List<SemesterSyncCandidate>, target: String = "stable-term"): List<SemesterSyncImportIssue> {
        val result = SemesterSyncImport.projectCandidates(items, target)
        assertTrue("Expected all-or-nothing failure", result is SemesterSyncImportResult.Failure)
        return (result as SemesterSyncImportResult.Failure).issues
    }

    private fun hasCode(issues: List<SemesterSyncImportIssue>, code: SemesterSyncImportIssueCode) =
        assertTrue("Expected issue " + code, issues.any { it.code == code })

    @Test
    fun forwardAndReverseRoundTripPreservesStableIdentitiesAndBusinessContent() {
        val source = snapshot(listOf(lesson(), lesson("2026-12-15")))
        val original = candidates(source)
        val result = success(original)

        assertEquals(source, result)
        assertEquals(original, candidates(result))
        assertEquals(1, result.version)
        assertEquals(2, result.semester.version)
        assertEquals(2, result.rowIds.map { it.courseId }.toSet().size)
        assertEquals(2, result.rowIds.map { it.lessonId }.toSet().size)
    }

    @Test
    fun semesterTitleUsesTheServersUnicodeCodePointLimit() {
        val source = snapshot().copy(title = "📚".repeat(200))
        assertEquals(source, success(candidates(source)))
        hasCode(failure(candidates(source).change("semester", "title", JsonPrimitive("📚".repeat(201)))),
            SemesterSyncImportIssueCode.TEXT_TOO_LONG)
    }

    @Test
    fun arbitraryInputOrderNormalizesRowsAndKeepsEachIdentityPaired() {
        val early = lesson(title = "早课")
        val late = lesson(title = "晚课").copy(start = "13:00", end = "14:00")
        val original = candidates(snapshot(listOf(early, late)))
        val expected = success(original)

        assertEquals(expected, success(original.reversed()))
        assertEquals(expected, success(listOf(original[3], original[2], original[4], original[0], original[1])))
        val pairings = expected.semester.rows.zip(expected.rowIds).toMap()
        assertEquals(SemesterRowIds("stable-course-0", "stable-lesson-0"), pairings[early])
        assertEquals(SemesterRowIds("stable-course-1", "stable-lesson-1"), pairings[late])
    }

    @Test
    fun convertsUtcToSchoolClockKeepingDeclaredLocalDateAndWeek() {
        val source = snapshot(listOf(lesson().copy(start = "00:10", end = "00:55")))
        val items = candidates(source)
        assertEquals(JsonPrimitive("2026-12-13T16:10:00Z"), items.last().data["started_at"])
        assertEquals(source, success(items))
        val kathmandu = snapshot(timezone = "Asia/Kathmandu")
        assertEquals(kathmandu, success(candidates(kathmandu)))
    }

    @Test
    fun unknownEndpointsKeepEmptyClocksEvenWithACompleteSchoolSchedule() {
        val sections = lesson().copy(start = "", end = "", periodStart = 1, periodEnd = 2)
        for (periods in listOf(emptyList(), listOf(SchoolPeriod("08:10", "08:55"), SchoolPeriod("09:05", "09:50")))) {
            val source = snapshot(listOf(sections), periods)
            val input = candidates(source)
            assertEquals(source, success(input))
            val absentZone = input.change("lesson", "timezone", JsonNull)
            val result = success(absentZone)
            assertEquals("", result.semester.rows.single().start)
            assertEquals("", result.semester.rows.single().end)
            assertEquals(1, result.semester.rows.single().periodStart)
            assertEquals(2, result.semester.rows.single().periodEnd)
        }
    }

    @Test
    fun legacyDefaultsAreAcceptedOnlyWhenFieldsAreAbsentNotExplicitNull() {
        val input = candidates().change("semester", "periods", null).change("course", "teacher", null)
            .change("lesson", "location", null)
        val result = success(input)
        assertEquals(emptyList<SchoolPeriod>(), result.semester.periods)
        assertEquals("", result.semester.rows.single().teacher)
        assertEquals("", result.semester.rows.single().location)
        for ((kind, field) in listOf("semester" to "periods", "course" to "teacher", "lesson" to "location")) {
            hasCode(failure(candidates().change(kind, field, JsonNull)), SemesterSyncImportIssueCode.INVALID_TYPE)
        }
    }

    @Test
    fun extraFieldsAndUnsupportedIdentityKindsCannotBeSilentlyDiscarded() {
        for (kind in listOf("semester", "course", "lesson")) {
            val issues = failure(candidates().change(kind, "synthetic-private-key", JsonNull))
            hasCode(issues, SemesterSyncImportIssueCode.UNKNOWN_FIELD)
            assertFalse(issues.toString().contains("synthetic-private-key"))
        }
        val extra = SemesterSyncCandidate("profile", "stable-profile", buildJsonObject { put("names", JsonNull) })
        hasCode(failure(candidates() + extra), SemesterSyncImportIssueCode.UNSUPPORTED_KIND)
        val nested = JsonArray(listOf(buildJsonObject { put("start", "08:10"); put("end", "08:55"); put("cookie", JsonNull) }))
        hasCode(failure(candidates().change("semester", "periods", nested)), SemesterSyncImportIssueCode.UNKNOWN_FIELD)
    }

    @Test
    fun rejectsMissingMultipleOrWrongSemesterInsteadOfPickingOne() {
        val items = candidates()
        hasCode(failure(items.filter { it.kind != "semester" }), SemesterSyncImportIssueCode.MISSING_SEMESTER)
        hasCode(failure(items + items.first().copy(objectId = "another-term")), SemesterSyncImportIssueCode.MULTIPLE_SEMESTERS)
        hasCode(failure(items, "another-term"), SemesterSyncImportIssueCode.WRONG_SEMESTER)
        hasCode(failure(items, "invalid id"), SemesterSyncImportIssueCode.INVALID_ID)
    }

    @Test
    fun rejectsMissingParentsAndCrossSemesterRelationships() {
        hasCode(failure(candidates().filter { it.kind != "course" }), SemesterSyncImportIssueCode.MISSING_PARENT)
        hasCode(failure(candidates().change("lesson", "course_id", JsonPrimitive("absent-course"))), SemesterSyncImportIssueCode.MISSING_PARENT)
        hasCode(failure(candidates().change("course", "semester_id", JsonPrimitive("other-term"))), SemesterSyncImportIssueCode.WRONG_SEMESTER)
        hasCode(failure(candidates().change("lesson", "semester_id", JsonPrimitive("other-term"))), SemesterSyncImportIssueCode.WRONG_SEMESTER)
    }

    @Test
    fun orphanCoursesAndMissingLessonsFailInsteadOfBecomingPartialTimetables() {
        val input = candidates(snapshot(listOf(lesson(), lesson("2026-12-15"))))
        hasCode(failure(input.filter { it.objectId != "stable-lesson-1" }), SemesterSyncImportIssueCode.ORPHAN_COURSE)
        hasCode(failure(input.filter { it.kind != "lesson" }), SemesterSyncImportIssueCode.INVALID_ROW_COUNT)
        val orphan = candidates()[1].copy(objectId = "orphan-course")
        hasCode(failure(candidates() + orphan), SemesterSyncImportIssueCode.ORPHAN_COURSE)
    }

    @Test
    fun sharedCourseIdentityIsUnsupportedRatherThanSplitIntoInventedIds() {
        val input = candidates(snapshot(listOf(lesson(), lesson("2026-12-15"))))
            .change("lesson", "course_id", JsonPrimitive("stable-course-0"), ordinal = 1)
            .filter { it.objectId != "stable-course-1" }
        val issues = failure(input)
        hasCode(issues, SemesterSyncImportIssueCode.UNSUPPORTED_SHARED_COURSE)
        assertEquals(setOf(0, 1), issues.filter { it.code == SemesterSyncImportIssueCode.UNSUPPORTED_SHARED_COURSE }.map { it.rowIndex }.toSet())
    }

    @Test
    fun duplicateOrInvalidStableIdsAreNotRegenerated() {
        val input = candidates()
        hasCode(failure(input + input[1]), SemesterSyncImportIssueCode.DUPLICATE_ID)
        hasCode(failure(input.dropLast(1) + input.last().copy(objectId = input[1].objectId)), SemesterSyncImportIssueCode.DUPLICATE_ID)
        hasCode(failure(input.dropLast(1) + input.last().copy(objectId = "invalid id")), SemesterSyncImportIssueCode.INVALID_ID)
    }

    @Test
    fun objectProtocolRejectsTombstonesMissingDataAndInvalidRevisions() {
        val input = candidates().mapIndexed { index, it -> PersonalSyncItem(it.kind, it.objectId, index + 1L, it.data) }
        assertEquals(snapshot(), (SemesterSyncImport.project(input, "stable-term") as SemesterSyncImportResult.Success).snapshot)
        val deleted = input.map { if (it.kind == "course") it.copy(data = null, deletedAt = "2026-12-17T00:00:00Z") else it }
        val tombstone = SemesterSyncImport.project(deleted, "stable-term") as SemesterSyncImportResult.Failure
        hasCode(tombstone.issues, SemesterSyncImportIssueCode.TOMBSTONE)
        hasCode(tombstone.issues, SemesterSyncImportIssueCode.MISSING_DATA)
        val revision = SemesterSyncImport.project(input.map { it.copy(revision = 0) }, "stable-term") as SemesterSyncImportResult.Failure
        hasCode(revision.issues, SemesterSyncImportIssueCode.INVALID_REVISION)
    }

    @Test
    fun requiresMatchingExplicitTimezoneForKnownEndpoints() {
        hasCode(failure(candidates().change("lesson", "timezone", JsonPrimitive("Asia/Tokyo"))), SemesterSyncImportIssueCode.UNSUPPORTED_TIMEZONE)
        hasCode(failure(candidates().change("lesson", "timezone", JsonNull)), SemesterSyncImportIssueCode.REQUIRED)
        for (zone in listOf("", "+08:00", "localtime", "Unknown/School")) {
            hasCode(failure(candidates().change("semester", "timezone", JsonPrimitive(zone))), SemesterSyncImportIssueCode.INVALID_TIMEZONE)
        }
    }

    @Test
    fun rejectsCrossLocalDayAndMismatchedDeclaredDateWithoutTruncating() {
        val crossDay = candidates().change("lesson", "started_at", JsonPrimitive("2026-12-14T15:30:00Z"))
            .change("lesson", "ended_at", JsonPrimitive("2026-12-14T16:30:00Z"))
        hasCode(failure(crossDay), SemesterSyncImportIssueCode.UNSUPPORTED_CROSS_DAY)
        hasCode(failure(candidates().change("lesson", "date", JsonPrimitive("2026-12-15"))), SemesterSyncImportIssueCode.INVALID_DATE)
        val reverse = candidates().change("lesson", "started_at", JsonPrimitive("2026-12-14T01:00:00Z"))
        hasCode(failure(reverse), SemesterSyncImportIssueCode.INVALID_TIME_RANGE)
    }

    @Test
    fun rejectsSecondsAndFractionalSecondsRatherThanRoundingToMinutes() {
        for (value in listOf("2026-12-14T00:10:01Z", "2026-12-14T00:10:00.001Z")) {
            hasCode(failure(candidates().change("lesson", "started_at", JsonPrimitive(value))), SemesterSyncImportIssueCode.UNSUPPORTED_PRECISION)
        }
        val plusUtc = candidates().change("lesson", "started_at", JsonPrimitive("2026-12-14T00:10:00+00:00"))
        assertEquals(snapshot(), success(plusUtc))
    }

    @Test
    fun rejectsOffsetAndMalformedUtcRatherThanTreatingItAsLocalClock() {
        for (value in listOf("2026-12-14T08:10:00+08:00", "2026-12-14T00:10:00-00:00", "2026-12-14T00:10:00", "0000-12-14T00:10:00Z")) {
            hasCode(failure(candidates().change("lesson", "started_at", JsonPrimitive(value))), SemesterSyncImportIssueCode.INVALID_UTC)
        }
    }

    @Test
    fun utcInDstRepeatedHourCannotLoseItsOffsetWhenStoredAsClock() {
        val source = snapshot(listOf(lesson("2026-11-01").copy(start = "00:30", end = "02:30")),
            timezone = "America/New_York", monday = "2026-10-26")
        for (value in listOf("2026-11-01T05:30:00Z", "2026-11-01T06:30:00Z")) {
            val issues = failure(candidates(source).change("lesson", "started_at", JsonPrimitive(value)))
            hasCode(issues, SemesterSyncImportIssueCode.UNSUPPORTED_DST_OVERLAP)
        }
    }

    @Test
    fun unambiguousEndpointsAcrossDstTransitionRoundTrip() {
        val spring = snapshot(listOf(lesson("2026-03-08").copy(start = "01:30", end = "03:30")),
            timezone = "America/New_York", monday = "2026-03-02")
        val autumn = snapshot(listOf(lesson("2026-11-01").copy(start = "00:30", end = "02:30")),
            timezone = "America/New_York", monday = "2026-10-26")
        assertEquals(spring, success(candidates(spring)))
        assertEquals(autumn, success(candidates(autumn)))
    }

    @Test
    fun localSchemaTextLimitIsPreservedAndOverlongOrControlTextFails() {
        val local = candidates().change("course", "title", JsonPrimitive("课".repeat(512)))
            .change("course", "teacher", JsonPrimitive("师".repeat(512)))
            .change("lesson", "location", JsonPrimitive("室".repeat(512)))
        val row = success(local).semester.rows.single()
        assertEquals(512, row.title.length)
        assertEquals(512, row.teacher.length)
        assertEquals(512, row.location.length)
        for ((kind, field) in listOf("course" to "title", "course" to "teacher", "lesson" to "location")) {
            hasCode(failure(candidates().change(kind, field, JsonPrimitive("x".repeat(513)))), SemesterSyncImportIssueCode.TEXT_TOO_LONG)
            hasCode(failure(candidates().change(kind, field, JsonPrimitive("line\nbreak"))), SemesterSyncImportIssueCode.INVALID_TEXT)
        }
    }

    @Test
    fun nullableAndScalarTypesAreStrictAndNoInheritancePayloadIsCollapsed() {
        val cases = listOf(
            Triple("semester", "weeks", JsonPrimitive("2")),
            Triple("course", "title", JsonNull),
            Triple("lesson", "week", JsonPrimitive(true)),
            Triple("lesson", "timezone", JsonArray(emptyList())),
            Triple("lesson", "started_at", JsonPrimitive(123)),
            Triple("lesson", "period_start", JsonPrimitive("1")),
        )
        for ((kind, field, value) in cases) {
            hasCode(failure(candidates().change(kind, field, value)), SemesterSyncImportIssueCode.INVALID_TYPE)
        }
    }

    @Test
    fun invalidSectionsOrOnlyOneKnownEndpointCannotCreateATemporaryLesson() {
        val section = snapshot(listOf(lesson().copy(start = "", end = "", periodStart = 1, periodEnd = 2)))
        for (input in listOf(
            candidates(section).change("lesson", "period_end", JsonNull),
            candidates(section).change("lesson", "period_start", JsonPrimitive(0)),
            candidates(section).change("lesson", "period_end", JsonPrimitive(31)),
        )) hasCode(failure(input), SemesterSyncImportIssueCode.INVALID_PERIOD_RANGE)
        hasCode(failure(candidates().change("lesson", "ended_at", JsonNull)), SemesterSyncImportIssueCode.MISSING_TIME)
        hasCode(failure(candidates(section).change("lesson", "period_start", JsonNull).change("lesson", "period_end", JsonNull)),
            SemesterSyncImportIssueCode.MISSING_TIME)
    }

    @Test
    fun periodsMustKeepTheirStrictStructureOrderAndThirtyEntryLimit() {
        val invalidPeriods = listOf(
            JsonArray(listOf(buildJsonObject { put("start", "8:10"); put("end", "08:55") })),
            JsonArray(listOf(buildJsonObject { put("start", "08:10"); put("end", "08:10") })),
            JsonArray(listOf(buildJsonObject { put("start", "08:10"); put("end", "09:00") },
                buildJsonObject { put("start", "08:59"); put("end", "09:45") })),
            JsonArray((0..30).map { buildJsonObject { put("start", "08:10"); put("end", "08:55") } }),
        )
        for (periods in invalidPeriods) hasCode(failure(candidates().change("semester", "periods", periods)), SemesterSyncImportIssueCode.INVALID_PERIODS)
    }

    @Test
    fun dateWeekAndOriginalSemesterRulesRemainRequired() {
        hasCode(failure(candidates().change("lesson", "week", JsonPrimitive(2))), SemesterSyncImportIssueCode.DATE_WEEK_MISMATCH)
        hasCode(failure(candidates().change("semester", "monday", JsonPrimitive("2026-12-15"))), SemesterSyncImportIssueCode.INVALID_DATE)
        hasCode(failure(candidates().change("semester", "weeks", JsonPrimitive(0))), SemesterSyncImportIssueCode.INVALID_WEEKS)
        hasCode(failure(candidates().change("lesson", "date", JsonPrimitive("2026-02-30"))), SemesterSyncImportIssueCode.INVALID_DATE)
        val input = candidates(snapshot(listOf(lesson(), lesson("2026-12-15"))))
            .change("lesson", "date", JsonPrimitive("2026-12-14"), ordinal = 1)
            .change("lesson", "started_at", JsonPrimitive("2026-12-14T00:10:00Z"), ordinal = 1)
            .change("lesson", "ended_at", JsonPrimitive("2026-12-14T00:55:00Z"), ordinal = 1)
        hasCode(failure(input), SemesterSyncImportIssueCode.DUPLICATE_LESSON)
    }

    @Test
    fun rowCountAndWholeSemesterBytesCannotExceedOriginalStorageLimits() {
        fun large(count: Int, text: String): List<SemesterSyncCandidate> {
            val base = candidates()
            val items = mutableListOf(base.first())
            repeat(count) { index ->
                val courseId = "large-course-" + index
                items += base[1].copy(objectId = courseId, data = JsonObject(base[1].data.toMutableMap().apply {
                    put("title", JsonPrimitive(text + index))
                    put("teacher", JsonPrimitive(text))
                }))
                items += base[2].copy(objectId = "large-lesson-" + index, data = JsonObject(base[2].data.toMutableMap().apply {
                    put("course_id", JsonPrimitive(courseId))
                    put("location", JsonPrimitive(text))
                }))
            }
            return items
        }
        hasCode(failure(large(5001, "合成")), SemesterSyncImportIssueCode.INVALID_ROW_COUNT)
        hasCode(failure(large(5000, "合".repeat(200))), SemesterSyncImportIssueCode.SEMESTER_TOO_LARGE)
    }

    @Test
    fun objectPayloadSizeAndIssuesDoNotLeakPrivateKeysOrValues() {
        val marker = "synthetic-private-marker"
        val items = candidates().change("course", "teacher", JsonPrimitive(marker.repeat(2000)))
        val before = items.map { it.data.toString() }
        val result = SemesterSyncImport.projectCandidates(items, "stable-term")
        assertTrue(result is SemesterSyncImportResult.Failure)
        hasCode((result as SemesterSyncImportResult.Failure).issues, SemesterSyncImportIssueCode.PAYLOAD_TOO_LARGE)
        assertFalse(result.toString().contains(marker))
        assertFalse(result.toString().contains("stable-course"))
        assertEquals(before, items.map { it.data.toString() })
    }
}
