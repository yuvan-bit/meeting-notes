package com.meetingnotes.app

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import com.meetingnotes.app.course.Lesson
import com.meetingnotes.app.course.Semester
import com.meetingnotes.app.data.NoteItem
import com.meetingnotes.app.data.NoteDetail
import com.meetingnotes.app.data.NotesPage
import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.UiStyle
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/**
 * Opens a clean visual canvas package with a synthetic local account. Never use
 * this runner on the normal package; build with -PcutawayUiPreview=true.
 */
class CutawayUiPreviewInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        start()
    }

    override fun onStart() {
        waitForIdleSync()
        val result = runCatching {
            val app = targetContext.applicationContext as MeetingApp
            check(app.packageName == "com.meetingnotes.app.cutawaypreview") {
                "Refusing to seed a non-preview app package"
            }
            app.container.settings.clearPairing()
            app.container.settings.savePairing(
                serverUrl = "http://127.0.0.1:9",
                token = "cutaway-preview-only",
                deviceId = "cutaway-preview-device",
                deviceName = "Cutaway visual canvas",
                deviceKind = "main",
                digestEnabled = false,
                userId = "987654321012345",
            )
            app.container.settings.setUiStyle(UiStyle.CUTAWAY)
            seedSyntheticLocalSamples(app)
            targetContext.startActivity(
                Intent(targetContext, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            waitForIdleSync()
        }
        finish(
            if (result.isSuccess) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply {
                putString("stream", result.exceptionOrNull()?.stackTraceToString() ?: "PASS isolated Cutaway visual canvas launched")
            },
        )
    }

    /** The preview package owns a separate filesDir; these labels and records are invented. */
    private fun seedSyntheticLocalSamples(app: MeetingApp) {
        check(app.packageName == "com.meetingnotes.app.cutawaypreview") {
            "Refusing to seed local preview samples outside the isolated package"
        }

        val now = ZonedDateTime.now(ZoneId.of("Asia/Shanghai")).withSecond(0).withNano(0)
        app.container.noteCache.clear()
        app.container.noteCache.saveList(
            NotesPage(
                total = 2,
                items = listOf(
                    NoteItem(
                        jobId = "cutaway-preview-note-01",
                        recordingId = "cutaway-preview-record-01",
                        title = "纸面与内部：设计观察",
                        contentType = "meeting",
                        topic = "版式实验",
                        summary = "合成样本：以纸白、墨线和局部光谱构成一页设计讨论记录。",
                        createdAt = now.minusHours(3).toOffsetDateTime().toString(),
                        durationS = 1460.0,
                    ),
                    NoteItem(
                        jobId = "cutaway-preview-note-02",
                        recordingId = "cutaway-preview-record-02",
                        title = "声场切片 / 第二次观测",
                        contentType = "course",
                        topic = "声音标本",
                        summary = "合成样本：记录节奏、层次与重复出现的听觉线索。",
                        createdAt = now.minusDays(1).toOffsetDateTime().toString(),
                        durationS = 2280.0,
                    ),
                ),
            ),
        )
        // Detail screens read from the same disk cache first. Supplying a local
        // specimen keeps the page reviewable even though this package has no API.
        app.container.noteCache.saveDetail(
            NoteDetail(
                jobId = "cutaway-preview-note-01",
                recordingId = "cutaway-preview-record-01",
                title = "纸面与内部：设计观察",
                contentType = "meeting",
                topic = "版式实验",
                summary = "合成样本：以纸白、墨线和局部光谱构成一页设计讨论记录。",
                createdAt = now.minusHours(3).toOffsetDateTime().toString(),
                durationS = 1460.0,
                minutesMarkdown = """# 观测记录

## 第一层 · 纸面
留白决定视线的入口。标题以粗重墨线压住页面，其余信息沿细线退后。

## 第二层 · 内部
虹彩只在关键动作出现：录音进度、重点标记、正在发生的提醒。

### 索引
- 00:12  环形读数的偏心位置
- 08:46  黑白图形与手写线条的冲突
""",
            ),
        )

        app.container.todoStore.replaceAll(
            listOf(
                TodoItem(
                    id = "cutaway-preview-todo-01",
                    title = "整理声音样本的索引卡",
                    detail = "合成待办 · 检查编号与时间标记",
                    dueAt = now.plusHours(2).toOffsetDateTime().toString(),
                    dueText = "今天",
                    duePrecision = "minute",
                    priority = "high",
                    createdAt = now.minusHours(1).toInstant().toString(),
                    updatedAt = now.toInstant().toString(),
                ),
                TodoItem(
                    id = "cutaway-preview-todo-02",
                    title = "归档一页课堂记录",
                    detail = "合成待办 · 无真实课堂或账号内容",
                    dueAt = now.plusDays(1).withHour(16).toOffsetDateTime().toString(),
                    dueText = "明天",
                    duePrecision = "minute",
                    createdAt = now.minusMinutes(30).toInstant().toString(),
                    updatedAt = now.toInstant().toString(),
                ),
            ),
        )

        val zone = ZoneId.of("Asia/Shanghai")
        val today = LocalDate.now(zone)
        val monday = today.with(TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        val view = app.container.semesterLocalStore.load()
        app.container.semesterLocalStore.saveConfirmed(
            view,
            Semester(
                version = 2,
                monday = monday.toString(),
                weeks = 16,
                rows = listOf(
                    Lesson(
                        title = "视觉语言与版式",
                        date = today.toString(),
                        start = "09:20",
                        end = "10:55",
                        location = "A-204",
                        teacher = "样例讲师",
                        week = 1,
                    ),
                    Lesson(
                        title = "声音叙事工作坊",
                        date = today.toString(),
                        start = "14:00",
                        end = "15:35",
                        location = "创作室 02",
                        teacher = "样例讲师",
                        week = 1,
                    ),
                ),
            ),
        )
    }
}
