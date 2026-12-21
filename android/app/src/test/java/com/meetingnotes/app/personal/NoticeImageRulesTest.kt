package com.meetingnotes.app.personal

import com.meetingnotes.app.data.chat.CapturedMessage
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class NoticeImageRulesTest {
    private val profile = Identity(names = listOf("", "  ", "小茗"), authorizedSource = true)
    private val message = CapturedMessage("msg1", "wechat", "实验班", sender = "老师", text = "",
        postedAt = "2026-12-18T00:00:00Z", capturedAt = "2026-12-18T00:00:01Z")
    private fun decide(text: String, identity: Identity = profile) = PersonalRules.evaluate(
        message.copy(text = text), identity, emptyList(), ZoneId.of("Asia/Shanghai"))

    @Test fun explicitAllIsOptedInAtSourceWithoutOptionalPersonalFields() {
        for (app in listOf("wechat", "wecom")) {
            val result = PersonalRules.evaluate(message.copy(app = app, text = "@所有人 明天提交报告"),
                Identity(authorizedSource = true), emptyList())
            assertTrue(result!!.confirmed)
        }
        assertNull(decide("@所有人 大家早上好"))
        assertNull(decide("@所有人 已经提交报告"))
        assertNull(decide("@所有人 已完成"))
        assertNull(decide("@所有人 有兴趣的同学请报名"))
        assertNull(decide("@所有人 请负责人提交报告"))
        assertNull(decide("@所有人 明天提交报告", Identity()))
        assertNull(decide("大家明天提交报告"))
        assertNull(decide("各位明天提交报告"))
    }

    @Test fun namesHaveRecipientBoundariesAndTaskEvidence() {
        assertTrue(decide("小茗请提交报告")!!.confirmed)
        assertTrue(decide("@小茗 请提交报告")!!.confirmed)
        assertNull(decide("小茗丰请提交报告"))
        assertNull(decide("@小茗同学 请提交报告"))
        assertNull(decide("小张请联系小茗提交报告"))
        assertNull(decide("小茗、王甲、李乙"))
        assertNull(decide("小茗是今天的主持人"))
        assertNull(decide("请提交报告", Identity(names = listOf("", " "))))
    }

    @Test fun ocrTableNameInMiddleDoesNotBorrowAnotherPersonsRow() {
        fun image(vararg rows: String, confidence: Double = .99) = PersonalRules.evaluate(
            message.copy(text = rows.joinToString("\n"), ocrRows = rows.toList(), ocrConfidence = confidence),
            profile, emptyList())
        assertTrue(image("1 | 小茗 | 提交实验报告")!!.confirmed)
        assertTrue(image("序号 1 姓名 小茗 任务 上传作业")!!.confirmed)
        assertNull(image("1 | 小茗丰 | 提交实验报告"))
        assertNull(image("1 | 小茗 | 已完成"))
        assertNull(image("1 | 小茗 | 无任务", "2 | 王甲 | 提交报告"))
        assertFalse(image("1 | 小茗 | 提交实验报告", confidence = .6)!!.confirmed)
        assertFalse(image("1 | 小茗 | 提交实验报告", confidence = .99)!!.reason.isBlank())
    }
}
