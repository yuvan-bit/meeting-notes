package com.meetingnotes.app.course

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class PeriodTimetableTest {
    private val periods = listOf(
        SchoolPeriod("08:10", "08:55"),
        SchoolPeriod("09:05", "09:50"),
        SchoolPeriod("10:10", "10:55"),
        SchoolPeriod("11:05", "11:50"),
        SchoolPeriod("14:00", "14:45"),
        SchoolPeriod("14:55", "15:40"),
    )

    private fun lesson(
        title: String = "设计基础",
        start: String = "08:10",
        end: String = "08:55",
        date: String = "2026-12-14",
        location: String = "A101",
        teacher: String = "王老师",
        week: Int = 1,
    ) = Lesson(title, date, start, end, location, teacher, week)

    private fun term(rows: List<Lesson>, slots: List<SchoolPeriod> = periods) =
        Semester(1, "2026-12-14", 18, rows, slots)

    private fun blocks(grid: PeriodTimetableGrid, date: String = "2026-12-14") = grid.days.getValue(date)

    @Test
    fun knownSchoolPeriodsSetOneStableAxisForEveryWeek() {
        val first = lesson(end = "09:50")
        val next = lesson(title = "英语", start = "14:00", end = "15:40", date = "2026-12-21", week = 2)

        val grid = buildPeriodTimetable(term(listOf(next, first)))

        assertTrue(grid.usesSchoolPeriods)
        assertEquals(listOf(1, 2, 3, 4, 5, 6), grid.slots.map { it.period })
        assertEquals(listOf("1", "2", "3", "4", "5", "6"), grid.slots.map { it.label })
        assertEquals(periods.map { it.start to it.end }, grid.slots.map { it.start to it.end })
        assertEquals(0, blocks(grid).single().startRow)
        assertEquals(2, blocks(grid).single().rowSpan)
        assertEquals(4, blocks(grid, next.date).single().startRow)
        assertEquals(2, blocks(grid, next.date).single().rowSpan)
    }

    @Test
    fun splitRecordsForTwoContinuousPeriodsBecomeOneCardWithoutLosingEitherRecord() {
        val first = lesson()
        val second = lesson(start = "09:05", end = "09:50")

        val block = blocks(buildPeriodTimetable(term(listOf(second, first)))).single()

        assertEquals(listOf(first, second), block.lessons)
        assertEquals(0, block.startRow)
        assertEquals(2, block.endRowExclusive)
        assertEquals("08:10", block.start)
        assertEquals("09:50", block.end)
        assertEquals(0, block.conflictCount)
    }

    @Test
    fun anUnusedTeachingPeriodKeepsSameCourseCardsSeparateEvenWithAShortClockGap() {
        val shortSlots = listOf(
            SchoolPeriod("08:00", "08:10"),
            SchoolPeriod("08:10", "08:20"),
            SchoolPeriod("08:20", "08:30"),
        )
        val grid = buildPeriodTimetable(term(listOf(
            lesson(start = "08:00", end = "08:10"),
            lesson(start = "08:20", end = "08:30"),
        ), shortSlots))

        assertEquals(listOf(0, 2), blocks(grid).map { it.startRow })
        assertEquals(listOf(1, 1), blocks(grid).map { it.rowSpan })
    }

    @Test
    fun adjacentPeriodNumbersDoNotMergeTheSameCourseAcrossLunch() {
        val grid = buildPeriodTimetable(term(listOf(
            lesson(start = "11:05", end = "11:50"),
            lesson(start = "14:00", end = "14:45"),
        )))

        assertEquals(listOf(3, 4), blocks(grid).map { it.startRow })
        assertEquals(2, groupPeriodBlocks(blocks(grid)).size)
    }

    @Test
    fun titleTeacherLocationAndDateMustMatchBeforeMerging() {
        val original = lesson()
        val second = lesson(start = "09:05", end = "09:50")
        for (changed in listOf(
            second.copy(title = "英语"),
            second.copy(teacher = "李老师"),
            second.copy(location = "A102"),
        )) {
            assertEquals(2, blocks(buildPeriodTimetable(term(listOf(original, changed)))).size)
        }
        val nextDay = second.copy(date = "2026-12-15")
        val grid = buildPeriodTimetable(term(listOf(original, nextDay)))
        assertEquals(2, grid.days.size)
        assertTrue(grid.days.values.all { it.single().lessons.size == 1 })
    }

    @Test
    fun rowConflictsRemainFullWidthAndChainedOverlapsFormOneGroup() {
        val grid = buildPeriodTimetable(term(listOf(
            lesson(title = "A", end = "09:50"),
            lesson(title = "B", start = "09:05", end = "10:55"),
            lesson(title = "C", start = "10:10", end = "11:50"),
            lesson(title = "D", start = "14:00", end = "14:45"),
        )))
        val day = blocks(grid)

        assertEquals(listOf(1, 2, 1, 0), day.map { it.conflictCount })
        assertEquals(listOf(2, 2, 2, 1), day.map { it.rowSpan })
        val groups = groupPeriodBlocks(day.reversed())
        assertEquals(listOf(3, 1), groups.map { it.blocks.size })
        assertEquals(0, groups.first().startRow)
        assertEquals(4, groups.first().endRowExclusive)
        assertEquals(listOf("A", "B", "C"), groups.first().blocks.map { it.title })
    }

    @Test
    fun twoCoursesTouchingAtARowBoundaryDoNotConflict() {
        val day = blocks(buildPeriodTimetable(term(listOf(
            lesson(title = "A", end = "09:50"),
            lesson(title = "B", start = "10:10", end = "11:50"),
        ))))

        assertEquals(listOf(0, 0), day.map { it.conflictCount })
        assertEquals(2, groupPeriodBlocks(day).size)
        assertTrue(groupPeriodBlocks(emptyList()).isEmpty())
    }

    @Test
    fun inferredRowsUseWholeSemesterEvidenceAndDoNotGiveObservedBreaksTheirOwnRow() {
        val spanning = lesson(end = "09:50")
        val first = lesson(title = "英语", date = "2026-12-15")
        val second = first.copy(start = "09:05", end = "09:50")
        val grid = buildPeriodTimetable(term(listOf(spanning, second, first), emptyList()))

        assertFalse(grid.usesSchoolPeriods)
        assertEquals(listOf("08:10" to "08:55", "09:05" to "09:50"), grid.slots.map { it.start to it.end })
        assertTrue(grid.slots.all { it.period == null })
        assertEquals(2, blocks(grid).single().rowSpan)
        assertEquals(2, blocks(grid, first.date).single().lessons.size)
        assertEquals(2, blocks(grid, first.date).single().rowSpan)
    }

    @Test
    fun unknownTimesAreKeptAsObservedWindowsWithoutInventingSchoolPeriods() {
        val early = lesson(start = "07:43", end = "08:37")
        val late = lesson(title = "晚课", start = "19:12", end = "21:26")
        val grid = buildPeriodTimetable(term(listOf(late, early), emptyList()))

        assertEquals(listOf("07:43" to "08:37", "19:12" to "21:26"), grid.slots.map { it.start to it.end })
        assertEquals(listOf(early, late), blocks(grid).flatMap { it.lessons })
        assertEquals(listOf(1, 1), blocks(grid).map { it.rowSpan })
    }

    @Test
    fun offTimetableLessonsRemainVisibleWithoutCreatingLunchRowsForNormalCourses() {
        val early = lesson(title = "晨读", start = "07:30", end = "08:00")
        val normal = lesson(end = "09:50")
        val lunch = lesson(title = "活动", start = "12:10", end = "12:40")
        val late = lesson(title = "晚自习", start = "18:00", end = "19:00")
        val grid = buildPeriodTimetable(term(listOf(late, lunch, normal, early)))

        assertEquals(9, grid.slots.size)
        assertEquals(listOf("07:30", "12:10", "18:00"), grid.slots.filter { it.period == null }.map { it.start })
        assertEquals(listOf(0, 1, 5, 8), blocks(grid).map { it.startRow })
        assertEquals(listOf(early, normal, lunch, late), blocks(grid).flatMap { it.lessons })
    }

    @Test
    fun partialPeriodCoursesKeepTheirRealTimesAndShareOneConflictCard() {
        val first = lesson(title = "A", start = "08:10", end = "08:30")
        val second = lesson(title = "B", start = "08:30", end = "08:55")
        val day = blocks(buildPeriodTimetable(term(listOf(first, second))))

        assertEquals(listOf(1, 1), day.map { it.conflictCount })
        assertEquals(listOf(first, second), groupPeriodBlocks(day).single().blocks.flatMap { it.lessons })
        assertEquals(listOf("08:10", "08:30"), day.map { it.start })
    }

    @Test
    fun highlyIrregularLegacyTimesStayBoundedAndKeepEveryRecord() {
        val courses = (0 until 40).map { i ->
            val minute = 8 * 60 + i
            val start = "%02d:%02d".format(minute / 60, minute % 60)
            val end = "%02d:%02d".format((minute + 10) / 60, (minute + 10) % 60)
            lesson(title = "课程$i", start = start, end = end)
        }
        val grid = buildPeriodTimetable(term(courses, emptyList()))

        assertTrue(grid.slots.size <= 24)
        assertEquals(courses.toSet(), blocks(grid).flatMap { it.lessons }.toSet())
        assertEquals(40, groupPeriodBlocks(blocks(grid)).single().blocks.size)
    }

    @Test
    fun schoolPeriodsRoundTripAndOldVersionOneJsonStillLoads() {
        val original = term(listOf(lesson()))
        val encoded = Json.encodeToString(original)
        assertEquals(original, Semester.read(encoded.byteInputStream()))

        val legacy = original.copy(periods = emptyList())
        val legacyJson = Json.encodeToString(legacy)
        assertFalse(legacyJson.contains("periods"))
        assertEquals(legacy, Semester.read(legacyJson.byteInputStream()))
    }

    @Test
    fun academicSectionImportRetainsItsSchoolAxisAfterStorage() {
        val parsed = parseAcademicTable(
            listOf(
                listOf("课程", "星期", "周次", "节次"),
                listOf("设计基础", "一", "1", "1-2"),
            ),
            LocalDate.parse("2026-12-14"),
            18,
            periods.joinToString("\n") { "${it.start}-${it.end}" },
        )
        val stored = Semester.read(Json.encodeToString(parsed).byteInputStream())

        assertEquals(periods, stored.periods)
        assertEquals(6, buildPeriodTimetable(stored).slots.size)
        assertEquals(2, blocks(buildPeriodTimetable(stored)).single().rowSpan)
    }

    @Test
    fun invalidSchoolPeriodsAreRejectedWhenReadingJson() {
        for (invalid in listOf(
            listOf(SchoolPeriod("08:55", "08:10")),
            listOf(SchoolPeriod("8:10", "08:55")),
            listOf(SchoolPeriod("08:10", "08:55"), SchoolPeriod("08:30", "09:00")),
            listOf(SchoolPeriod("09:05", "09:50"), SchoolPeriod("08:10", "08:55")),
        )) {
            val encoded = Json.encodeToString(term(listOf(lesson()), invalid))
            assertTrue(runCatching { Semester.read(encoded.byteInputStream()) }.isFailure)
        }
    }

    @Test
    fun inputOrderCannotChangeGroupingOrConflictPresentation() {
        val courses = listOf(
            lesson(title = "B"),
            lesson(title = "B", start = "09:05", end = "09:50"),
            lesson(title = "A", end = "09:50"),
        )
        val first = buildPeriodTimetable(term(courses))
        val reversed = buildPeriodTimetable(term(courses.reversed()))

        assertEquals(first, reversed)
        assertEquals(groupPeriodBlocks(blocks(first)), groupPeriodBlocks(blocks(reversed).reversed()))
    }

    @Test
    fun emptyTermRetainsKnownSchoolRowsAndNeedsNoInventedDefaultTimes() {
        val known = buildPeriodTimetable(term(emptyList()))
        val unknown = buildPeriodTimetable(term(emptyList(), emptyList()))

        assertEquals(periods.size, known.slots.size)
        assertTrue(known.days.isEmpty())
        assertTrue(unknown.slots.isEmpty())
        assertTrue(unknown.days.isEmpty())
    }

    private fun sectionLesson(first: Int, last: Int = first, title: String = "设计基础") =
        lesson(title = title, start = "", end = "").copy(periodStart = first, periodEnd = last)

    @Test
    fun sectionOnlyCoursesKeepStableNumberedRowsAcrossWeeksWithoutInventedClocks() {
        val first = sectionLesson(1, 2)
        val secondWeek = sectionLesson(7, 8, "英语").copy(date = "2026-12-21", week = 2)
        val grid = buildPeriodTimetable(term(listOf(secondWeek, first), emptyList()).copy(version = 2))

        assertTrue(grid.usesSchoolPeriods)
        assertEquals((1..8).toList(), grid.slots.map { it.period })
        assertTrue(grid.slots.all { it.start.isEmpty() && it.end.isEmpty() })
        assertEquals(0, blocks(grid).single().startRow)
        assertEquals(2, blocks(grid).single().rowSpan)
        assertEquals(6, blocks(grid, secondWeek.date).single().startRow)
        assertEquals(2, blocks(grid, secondWeek.date).single().rowSpan)
        assertFalse(grid.hasCompleteClockAxis)
        assertFalse(blocks(grid).single().hasClockTime)
        assertEquals("", blocks(grid).single().start)
        assertEquals("", blocks(grid).single().end)
    }

    @Test
    fun adjacentUnknownPeriodsMergeWithoutGuessingALunchBreak() {
        val courses = listOf(sectionLesson(4), sectionLesson(5))
        val grid = buildPeriodTimetable(term(courses, emptyList()).copy(version = 2))

        assertEquals(courses, blocks(grid).single().lessons)
        assertEquals(3, blocks(grid).single().startRow)
        assertEquals(2, blocks(grid).single().rowSpan)
    }

    @Test
    fun realSchoolTimingsResolveSectionCoursesAndKeepLunchSeparate() {
        val courses = listOf(sectionLesson(4), sectionLesson(5))
        val grid = buildPeriodTimetable(term(courses).copy(version = 2))

        assertEquals(2, blocks(grid).size)
        assertEquals(listOf("11:05", "14:00"), blocks(grid).map { it.start })
        assertTrue(blocks(grid).all { it.hasClockTime })
        assertTrue(grid.hasCompleteClockAxis)
        assertEquals(courses, blocks(grid).flatMap { it.lessons }.map { it.copy(start = "", end = "") })
    }

    @Test
    fun spanningClockEvidenceDoesNotSplitAMultiPeriodLessonIntoFakeTimes() {
        val combined = lesson(start = "08:10", end = "09:50").copy(periodStart = 1, periodEnd = 2)
        val grid = buildPeriodTimetable(term(listOf(combined, sectionLesson(3, 4, "英语")), emptyList()).copy(version = 2))

        assertEquals(listOf("08:10", "", "", ""), grid.slots.map { it.start })
        assertEquals(listOf("", "09:50", "", ""), grid.slots.map { it.end })
        assertEquals(2, blocks(grid).first().rowSpan)
        assertFalse(grid.hasCompleteClockAxis)
    }

    @Test
    fun conflictingClockEvidenceLeavesUnknownBoundaryLabelsBlank() {
        val first = lesson(title = "A", start = "08:10", end = "08:55").copy(periodStart = 1, periodEnd = 1)
        val other = lesson(title = "B", start = "08:20", end = "08:55").copy(periodStart = 1, periodEnd = 1)
        val grid = buildPeriodTimetable(term(listOf(first, other), emptyList()).copy(version = 2))

        assertEquals("", grid.slots.single().start)
        assertEquals("08:55", grid.slots.single().end)
        assertEquals(setOf(first, other), blocks(grid).flatMap { it.lessons }.toSet())
        assertFalse(grid.hasCompleteClockAxis)
    }

    @Test
    fun mixedNumberedAndClockOnlyCoursesRemainVisibleWithoutGuessingTheirRelation() {
        val numbered = sectionLesson(1, 2)
        val clockOnly = lesson(title = "社团活动", start = "18:30", end = "20:00")
        val grid = buildPeriodTimetable(term(listOf(clockOnly, numbered), emptyList()).copy(version = 2))

        assertEquals(listOf(1, 2, null), grid.slots.map { it.period })
        assertEquals("18:30", grid.slots.last().start)
        assertEquals("20:00", grid.slots.last().end)
        assertEquals(setOf(numbered, clockOnly), blocks(grid).flatMap { it.lessons }.toSet())
        assertEquals(listOf(0, 2), blocks(grid).map { it.startRow })
        assertFalse(grid.hasCompleteClockAxis)
    }

    @Test
    fun clockOnlyCoursesUseKnownSchoolRowsWhenTheRealTimesCoverThem() {
        val numbered = sectionLesson(3, 4)
        val clockOnly = lesson(title = "阅读", end = "09:50")
        val grid = buildPeriodTimetable(term(listOf(numbered, clockOnly)).copy(version = 2))

        assertEquals(periods.size, grid.slots.size)
        assertEquals(listOf(0, 2), blocks(grid).map { it.startRow })
        assertEquals(listOf(2, 2), blocks(grid).map { it.rowSpan })
        assertTrue(grid.hasCompleteClockAxis)
    }

    @Test
    fun sectionOnlyConflictsPreserveAllCoursesInsideTheSharedFullWidthGroup() {
        val first = sectionLesson(1, 2, "A")
        val second = sectionLesson(2, 3, "B")
        val following = sectionLesson(4, 4, "C")
        val grid = buildPeriodTimetable(term(listOf(second, following, first), emptyList()).copy(version = 2))
        val day = blocks(grid)

        assertEquals(listOf(1, 1, 0), day.map { it.conflictCount })
        assertEquals(listOf(2, 1), groupPeriodBlocks(day).map { it.blocks.size })
        assertEquals(setOf(first, second, following), day.flatMap { it.lessons }.toSet())
        assertEquals(grid, buildPeriodTimetable(term(listOf(first, following, second), emptyList()).copy(version = 2)))
    }
}
