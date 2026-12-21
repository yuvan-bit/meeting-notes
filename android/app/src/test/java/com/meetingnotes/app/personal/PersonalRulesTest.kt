package com.meetingnotes.app.personal

import com.meetingnotes.app.data.*
import com.meetingnotes.app.data.chat.*
import com.meetingnotes.app.recording.SignalMonitor
import java.time.*
import org.junit.Assert.*
import org.junit.Test

class PersonalRulesTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = Instant.parse("2026-12-15T04:10:00Z")
    private val profile = Identity(listOf("小茗"), listOf("第二组"), everyone = true)
    private val msg = CapturedMessage("m", "wechat", "实验群", sender = "老师", text = "",
        postedAt = now.toString(), capturedAt = now.toString())
    private val task = TodoItem("local_1", title = "交报告", app = msg.app, sourceTitle = msg.title,
        sourceClientMsgIds = listOf("origin"), localSenderHash = ChatText.hash("老师"),
        dueAt = "2026-12-15T07:00:00Z", createdAt = now.minusSeconds(120).toString())
    private fun decide(text: String, who: Identity = profile, items: List<TodoItem> = emptyList()) =
        PersonalRules.evaluate(msg.copy(text = text), who, items, zone)

    @Test fun groupAndDirect() {
        assertTrue(decide("明天能把表发我吗", Identity(direct = true))!!.confirmed)
        assertNull(decide("你帮我拿一下"))
        assertTrue(decide("@小茗 请确认参加")!!.confirmed)
        assertNull(decide("@小茗同学 请确认参加"))
        assertNull(decide("@小张 请代表大家提交"))
        assertNull(decide("第三组每人交报告"))
        assertTrue(decide("全班每人选一场")!!.confirmed)
        assertTrue(decide("已提交，请你确认一下", Identity(direct = true))!!.confirmed)
        assertTrue(decide("第二组组长请确认", Identity(groups = listOf("第二组", "第二组组长")))!!.confirmed)
        assertNull(decide("有人愿意报名吗"))
        assertFalse(decide("第二组组长请确认")!!.confirmed)
        assertNull(decide("引用“@小茗 请确认”"))
        assertNull(decide("我交了"))
        assertNull(decide("我来订车"))
        assertTrue(PersonalRules.evaluate(msg.copy(sender = "小茗", text = "我来订车"), profile, emptyList(), zone)!!.confirmed)
    }

    @Test fun correctionsRequireUniqueRecentUneditedSource() {
        val text = "第二组每人今天 15:00 前交报告"
        val result = decide(text)!!
        assertTrue(result.confirmed)
        assertEquals(task.dueAt, result.time.at)
        assertFalse(PersonalRules.taskTitle(text, result.time).contains("15:00"))
        val change = "更正，16:00 前交"
        val revised = decide(change, items = listOf(task))!!
        assertEquals(task.id, revised.changeId)
        assertEquals("2026-12-15T08:00:00Z", revised.time.at)
        listOf(listOf(task, task.copy(id = "b")),
            listOf(task.copy(lastCorrectionAt = now.plusSeconds(5).toString())),
            listOf(task.copy(dueAt = "2026-12-16T07:00:00Z"))).forEach {
            val review = decide(change, items = it)!!
            assertNull(review.changeId)
            assertFalse(review.confirmed)
        }
        listOf(task.copy(status = "done"), task.copy(manuallyEdited = true),
            task.copy(localSenderHash = "different"), task.copy(sourceTitle = "另一群"),
            task.copy(originalPostedAt = now.minusSeconds(10000).toString())).forEach {
            assertNull(decide(change, items = listOf(it)))
        }
        assertFalse(decide("刚才那份不用交", items = listOf(task))!!.confirmed)
        assertFalse(decide("改到 B302", items = listOf(task))!!.confirmed)
    }

    @Test fun dates() {
        fun time(text: String) = PersonalRules.deadline(text, now.atZone(zone))
        assertEquals("2026-12-16T07:30:00Z", time("明天下午3点半").at)
        assertEquals("2026-12-16", time("明日").date)
        assertEquals("2026-12-17T09:00:00Z", time("后天17：00").at)
        assertEquals("2027-01-02T01:00:00Z", time("2027年1月2日9点").at)
        for (text in listOf("周四15:00", "明天或后天15点", "15:00改16:00", "2月30日13点", "下午3点一刻", "23:99", "18号16点")) {
            assertNull(text, time(text).at)
        }
        assertNull(PersonalRules.deadline("明天15点", null).at)
    }

    @Test fun alerts() {
        val ms = now.toEpochMilli()
        assertEquals(Instant.parse("2026-12-15T06:45:00Z").toEpochMilli(), ReminderPlan.trigger(task, ms))
        val unknown = task.copy(status = "suggested")
        assertNull(ReminderPlan.trigger(unknown, ms))
        assertNull(ReminderPlan.trigger(task.copy(forMe = false), ms))
        assertNull(ReminderPlan.trigger(task.copy(status = "done"), ms, ms + 600000))
        assertEquals(ms + 600000, ReminderPlan.trigger(task.copy(dueAt = null), ms, ms + 600000))
        assertEquals(task, ReminderPlan.next(listOf(unknown, task.copy(dueAt = null), task)))
    }

    @Test fun editsDuringUploadSurviveIdChange() {
        val create = TodoPendingOp("create", task.id)
        val edit = TodoPendingOp("update", task.id)
        val remote = TodoItem("server", title = "旧标题", updatedAt = now.toString())
        val state = TodoStoreState(items = listOf(task), pendingOps = listOf(create, edit)).acknowledged(create, remote)
        assertEquals(task.title, state.items.single().title)
        assertEquals("server", state.pendingOps.single().todoId)
        assertEquals(task.id, state.items.single().reminderKey)
        val final = state.acknowledged(state.pendingOps.single(), remote.copy(title = task.title))
        assertTrue(final.pendingOps.isEmpty())
        assertEquals(task.sourceClientMsgIds, final.items.single().sourceClientMsgIds)
        assertEquals(task.id, final.items.single().reminderKey)
    }

    @Test fun legacyServerCannotLoseTaskOwnershipOrHoldManualEdits() {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("source_client_msg_id", kotlinx.serialization.json.JsonPrimitive("msg1"))
        }
        val queue = listOf(TodoPendingOp("create", "phone", body), TodoPendingOp("complete", "phone"),
            TodoPendingOp("create", "manual"))
        assertEquals(queue.last(), nextReadyOperation(queue, false))
        assertEquals(queue.first(), nextReadyOperation(queue, true))
        assertNull(nextReadyOperation(queue.take(2), false))
    }

    @Test fun digitalSilenceIsContinuousAndResets() {
        val monitor = SignalMonitor()
        assertFalse(monitor.sample(0, 0))
        assertFalse(monitor.sample(14000, 0))
        assertTrue(monitor.sample(15000, 0))
        assertFalse(monitor.sample(16000, 1))
        assertFalse(monitor.sample(17000, 0))
        assertFalse(monitor.sample(32000, null))
    }
}
