package com.meetingnotes.app.personal

import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.TodoPendingOp
import com.meetingnotes.app.data.TodoStoreState
import com.meetingnotes.app.data.acknowledged
import com.meetingnotes.app.data.belongsInMyList
import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.data.chat.ChatText
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

/** Synthetic notifications and a fictional profile; no captured personal messages. */
class PersonalResponsibilityTest {
    private val now = Instant.parse("2026-12-17T04:00:00Z")
    private val zone = ZoneId.of("Asia/Shanghai")
    private val profile = Identity(names = listOf("小岚"), groups = listOf("第三组"), everyone = true)
    private val message = CapturedMessage("synthetic", "wechat", "虚构测试群", sender = "通知员", text = "",
        postedAt = now.toString(), capturedAt = now.toString())
    private fun decide(text: String, identity: Identity = profile, existing: List<TodoItem> = emptyList()) =
        PersonalRules.evaluate(message.copy(text = text), identity, existing, zone)
    private val task = TodoItem("local_synthetic", title = "提交报告", app = message.app,
        sourceTitle = message.title, sourceClientMsgIds = listOf("origin"),
        localSenderHash = ChatText.hash("通知员"), originalPostedAt = now.minusSeconds(60).toString(),
        createdAt = now.minusSeconds(60).toString(), dueAt = "2026-12-17T07:00:00Z")

    @Test fun actionWithoutPersonalLinkCreatesNoTaskOrReview() {
        listOf("请明天提交报告", "你帮我拿一下材料", "明天15点参加会议").forEach {
            assertNull(it, decide(it, Identity()))
        }
        assertNull(decide("你帮我拿一下材料"))
        assertNull(decide("大家明天提交报告", Identity()))
        assertNull(decide("大家明天提交报告", profile.copy(everyone = false)))
        assertTrue(decide("大家明天提交报告")!!.confirmed)
        assertTrue(decide("第三组明天提交报告", profile.copy(everyone = false))!!.confirmed)
        assertTrue(decide("明天请提交报告", Identity(direct = true))!!.confirmed)
    }

    @Test fun personalLinkStillNeedsAnActionRequest() {
        listOf(
            "@小岚 明天的作业在这里",
            "@小岚 分享报名指南",
            "@小岚 活动预告，明天报名开始",
            "@所有人 讨论下周提交方案",
            "@所有人 欢迎报名参加讲座",
            "@小岚 有兴趣可以报名",
            "第三组自愿报名参加活动",
            "@小岚 报告已经提交",
            "@小岚 报名成功",
            "转发：第三组明天提交材料",
            "引用“@小岚 请提交材料”",
            "@小岚 引用：第三组明天提交材料",
        ).forEach { assertNull(it, decide(it)) }
        // A guide or completion report may accompany a separate, explicit new request.
        assertTrue(decide("@小岚 提交方式见附件，请你明天提交材料")!!.confirmed)
        assertTrue(decide("已提交，请你确认一下", Identity(direct = true))!!.confirmed)
    }

    @Test fun clearOtherRecipientsAndKnownExcludedRolesAreNotMine() {
        listOf("@小陆 请代表大家提交", "小陆，请明天提交报告", "张三，明天提交报告").forEach {
            assertNull(it, decide(it))
            assertNull(it, decide(it, Identity(direct = true)))
        }
        assertNull(decide("第二组每人交报告"))
        assertNull(decide("第三组组长请确认", profile.copy(groups = listOf("第三组", "普通组员"))))
        assertTrue(decide("第三组组长请确认", profile.copy(groups = listOf("第三组", "组长")))!!.confirmed)
        assertTrue(decide("@小岚 请联系负责人确认时间")!!.confirmed)
        assertTrue(decide("第三组请联系负责人确认时间")!!.confirmed)
    }

    @Test fun reviewRequiresPersonalEvidenceAndDoesNotScheduleAnAlarm() {
        val role = decide("第三组组长请确认")!!
        assertFalse(role.confirmed)
        assertTrue(role.reason.contains("第三组"))
        val partial = PersonalRules.evaluate(message.copy(text = "@小岚 明天15点请提交报告", possiblyTruncated = true),
            profile, emptyList(), zone)!!
        assertFalse(partial.confirmed)
        assertTrue(partial.reason.contains("点名"))
        val review = task.copy(status = "suggested", forMe = false, assignee = "unknown",
            dueAt = partial.time.at, localOwnershipEvidence = partial.reason)
        assertTrue(review.belongsInMyList())
        assertNull(ReminderPlan.trigger(review, now.toEpochMilli()))
        assertNull(ReminderPlan.next(listOf(review)))
    }

    @Test fun selfCommitmentsDoNotAssignSomeoneElsesFirstPersonMessage() {
        assertNull(decide("我来订车"))
        val own = PersonalRules.evaluate(message.copy(sender = "小岚", text = "我来订车"),
            profile, emptyList(), zone)!!
        assertTrue(own.confirmed)
        assertTrue(own.reason.contains("主动承诺"))
    }

    @Test fun sameEventNeverRevivesAUserDecisionButNewDayCanCreateANewTask() {
        val text = "@小岚 明天提交报告"
        val original = task.copy(sourceClientMsgIds = listOf(message.clientMsgId), evidence = text,
            originalPostedAt = message.postedAt)
        listOf(original.copy(status = "done"), original.copy(status = "dismissed"),
            original.copy(manuallyEdited = true), original.copy(deletedAt = now.toString()),
            original.copy(forMe = false, assignee = "other")).forEach {
            assertNull(decide(text, existing = listOf(it)))
            assertNull(PersonalRules.evaluate(message.copy(clientMsgId = "same-event-new-id", text = text),
                profile, listOf(it), zone))
        }
        assertTrue(PersonalRules.evaluate(message.copy(clientMsgId = "next-day", text = text,
            postedAt = now.plusSeconds(86400).toString()), profile, listOf(original.copy(status = "done")), zone)!!.confirmed)
    }

    @Test fun changesNeedAnExistingOpenTaskAndRespectManualTime() {
        listOf("取消明天提交报告", "改到明天16点提交").forEach { assertNull(decide(it)) }
        val change = "更正，16:00前交"
        listOf(task.copy(status = "done"), task.copy(status = "dismissed"),
            task.copy(manuallyEdited = true), task.copy(forMe = false),
            task.copy(deletedAt = now.toString())).forEach {
            assertNull(decide(change, existing = listOf(it)))
        }
        val revised = decide(change, existing = listOf(task))!!
        assertEquals(task.id, revised.changeId)
        assertTrue(revised.confirmed)
        assertFalse(decide("刚才的任务不用交", existing = listOf(task))!!.confirmed)
    }

    @Test fun personalListKeepsManualConfirmationAndOnlyEvidenceBackedUnknownReviews() {
        val unknown = task.copy(status = "suggested", forMe = false, assignee = "unknown")
        assertFalse(unknown.belongsInMyList())
        assertFalse(unknown.copy(localOwnershipEvidence = " " ).belongsInMyList())
        assertTrue(unknown.copy(localOwnershipEvidence = "消息点名了你，内容仍需核对").belongsInMyList())
        assertFalse(unknown.copy(assignee = "other", localOwnershipEvidence = "消息点名了你").belongsInMyList())
        assertTrue(unknown.copy(status = "open", forMe = true, manuallyEdited = true).belongsInMyList())
    }

    @Test fun oldJsonDefaultsToNoEvidenceAndAcknowledgementsKeepLocalBasisAndSource() {
        val old = Json.decodeFromString<TodoItem>("""{"id":"legacy","title":"旧待确认","status":"suggested","assignee":"unknown","for_me":false}""")
        assertNull(old.localOwnershipEvidence)
        assertFalse(old.belongsInMyList())
        val local = task.copy(status = "suggested", forMe = false, assignee = "unknown",
            localOwnershipEvidence = "你属于第三组，内容仍需核对", evidence = "完整原通知的上下文")
        val create = TodoPendingOp("create", task.id)
        val remote = local.copy(id = "remote_synthetic", localOwnershipEvidence = null,
            sourceClientMsgIds = emptyList(), originalPostedAt = null)
        val state = TodoStoreState(items = listOf(local), pendingOps = listOf(create)).acknowledged(create, remote)
        assertEquals(local.localOwnershipEvidence, state.items.single().localOwnershipEvidence)
        assertEquals(local.sourceClientMsgIds, state.items.single().sourceClientMsgIds)
        assertEquals(local.originalPostedAt, state.items.single().originalPostedAt)
        assertEquals(local.evidence, state.items.single().evidence)
        assertTrue(state.items.single().belongsInMyList())
    }
}
