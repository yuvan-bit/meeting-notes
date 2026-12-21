package com.meetingnotes.app.capture

import com.meetingnotes.app.course.AcademicTextRecognizer
import com.meetingnotes.app.course.CourseImage
import com.meetingnotes.app.course.OCR_MODEL
import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.personal.Identity
import com.meetingnotes.app.personal.PersonalRules
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class ChatRasterOcrTest {
    @Test fun syntheticTableRunsOfflineRecognizerAndPreservesPersonalTaskRow() {
        val source = Class.forName("javax.imageio.ImageIO").getMethod("read", File::class.java)
            .invoke(null, File("../../tests/fixtures/chat-task-table.png"))
        val type = source.javaClass
        val width = type.getMethod("getWidth").invoke(source) as Int
        val height = type.getMethod("getHeight").invoke(source) as Int
        val getRgb = type.methods.first { it.name == "getRGB" && it.parameterCount == 7 }
        val image = CourseImage(width, height)
        repeat(height) { y -> image.put(y, getRgb.invoke(source, 0, y, width, 1, null, 0, width) as IntArray, 1) }
        type.getMethod("flush").invoke(source)
        val result = AcademicTextRecognizer(File("src/main/assets/" + OCR_MODEL).readBytes(),
            File("src/main/assets/ocr/characters.txt").readText()).use { recognizeChatRaster(image, it) }
        assertEquals(4, result.rows.size)
        assertTrue(result.text, result.rows[1].contains("小茗"))
        assertTrue(result.text, result.rows[1].contains("提交实验报告"))
        assertTrue(result.confidence in 0.0..1.0)
        val origin = CapturedMessage("synthetic-image", "wechat", "合成实验班", text = result.text,
            postedAt = "2026-12-18T00:00:00Z", capturedAt = "2026-12-18T00:00:01Z")
        val messages = ocrMessages(origin, result.rows, result.confidence)
        val decisions = messages.mapNotNull { PersonalRules.evaluate(it, Identity(names = listOf("小茗")), emptyList()) }
        assertEquals(1, decisions.size)
        assertNotEquals(messages[0].clientMsgId, messages[1].clientMsgId)
        assertEquals(messages.map { it.clientMsgId }, ocrMessages(origin, result.rows, result.confidence).map { it.clientMsgId })
    }
}
