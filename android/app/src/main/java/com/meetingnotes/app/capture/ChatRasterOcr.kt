package com.meetingnotes.app.capture

import com.meetingnotes.app.course.AcademicTextRecognizer
import com.meetingnotes.app.course.CourseImage

internal fun recognizeChatRaster(
    image: CourseImage, reader: AcademicTextRecognizer, ensureActive: () -> Unit = {},
): ChatImageText {
    val rows = detectOcrRows(image.w, image.h) { x, y -> image.sample(x, y, 1) < 155 }
    val scores = mutableListOf<Double>()
    val texts = rows.mapNotNull { row ->
        ensureActive()
        row.boxes.map { box ->
            val text = reader.readWithConfidence(image, box.left, box.top, box.right, box.bottom)
            if (text.text.isNotBlank()) scores += text.confidence
            text.text.trim()
        }.filter { it.isNotBlank() }.joinToString("\t").takeIf { it.isNotBlank() }
    }
    require(texts.isNotEmpty()) { "未识别到文字，请选择清晰、正向的聊天原图或手动输入。" }
    return ChatImageText(texts, scores.minOrNull() ?: 0.0,
        listOf("请核对姓名、数字、行列对应和截止时间。复杂排版或旋转图片可能漏读。"))
}
