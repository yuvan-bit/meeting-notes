package com.meetingnotes.app.course

import com.meetingnotes.app.data.OrganizationLesson
import com.meetingnotes.app.data.RecordingClassification
import org.junit.Assert.*
import org.junit.Test

class LocalClassificationPolicyTest {
    private val ref = RecordingCourseRef("semester-a", "course-a", "lesson-a", "示例课", "2026-12-18", "09:00", "10:00", "Asia/Shanghai")
    private val lesson = OrganizationLesson("semester-a", "lesson-a", "示例课", "2026-12-18")
    private val local = RecordingCourseAssociation("local-1", listOf(ref), true, "manual", 1)
    private val remote = RecordingClassification("recording-1")

    @Test
    fun `manual lock is published using stable lesson identity even if title changed`() {
        val result = LocalClassificationPolicy.decide(local, remote, listOf(lesson.copy(title = "新标题"))) as LocalLockPublication.Publish
        assertEquals("course", result.kind)
        assertEquals("lesson-a", result.lessons.single().lessonId)
    }

    @Test
    fun `same title cannot silently match a different stable lesson or semester`() {
        assertTrue(LocalClassificationPolicy.decide(local, remote, listOf(lesson.copy(lessonId = "other"))) is LocalLockPublication.Blocked)
        assertTrue(LocalClassificationPolicy.decide(local, remote, listOf(lesson.copy(semesterId = "other"))) is LocalLockPublication.Blocked)
    }

    @Test
    fun `different cloud manual correction blocks automatic local overwrite`() {
        val lockedMeeting = remote.copy(kind = "meeting", locked = true, revision = 4)
        assertTrue(LocalClassificationPolicy.decide(local, lockedMeeting, listOf(lesson)) is LocalLockPublication.Blocked)
        val same = remote.copy(kind = "course", locked = true, revision = 3, courses = listOf(lesson))
        assertEquals(LocalLockPublication.AlreadyPublished, LocalClassificationPolicy.decide(local, same, listOf(lesson)))
    }

    @Test
    fun `manual unclassified lock needs no fabricated lesson and unlocked item never writes`() {
        val empty = LocalClassificationPolicy.decide(local.copy(courses = emptyList()), remote, emptyList()) as LocalLockPublication.Publish
        assertEquals("unclassified", empty.kind)
        assertTrue(empty.lessons.isEmpty())
        assertEquals(LocalLockPublication.None, LocalClassificationPolicy.decide(local.copy(locked = false), remote, listOf(lesson)))
    }
}
