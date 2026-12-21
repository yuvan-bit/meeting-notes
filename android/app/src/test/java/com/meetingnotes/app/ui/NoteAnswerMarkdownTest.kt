package com.meetingnotes.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NoteAnswerMarkdownTest {
    @Test fun plainMarkdownStaysProse() {
        val blocks = NoteAnswerMarkdown.parse("**结论**：勾股定理成立。\n\n- 适用于直角三角形")
        assertEquals(1, blocks.size)
        val prose = blocks.single() as NoteAnswerBlock.Prose
        assertTrue(prose.markdown.contains("**结论**"))
        assertTrue(prose.markdown.contains("- 适用于直角三角形"))
    }

    @Test fun fencedCodeBlockGetsLanguageAndCopyableBody() {
        val blocks = NoteAnswerMarkdown.parse(
            "先看代码：\n```kotlin\nfun main() {\n    println(\"hi\")\n}\n```\n完成。"
        )
        assertEquals(3, blocks.size)
        assertEquals("先看代码：", (blocks[0] as NoteAnswerBlock.Prose).markdown)
        val code = blocks[1] as NoteAnswerBlock.Code
        assertEquals("kotlin", code.language)
        assertEquals("fun main() {\n    println(\"hi\")\n}", code.code)
        assertTrue(code.complete)
        assertEquals("完成。", (blocks[2] as NoteAnswerBlock.Prose).markdown)
    }

    @Test fun unclosedFenceWhileStreamingIsCodeBlock() {
        val blocks = NoteAnswerMarkdown.parse("思路如下：\n```python\nfor i in range(3):\n    print(i)")
        assertEquals(2, blocks.size)
        val code = blocks[1] as NoteAnswerBlock.Code
        assertEquals("python", code.language)
        assertEquals("for i in range(3):\n    print(i)", code.code)
        assertFalse(code.complete)
    }

    @Test fun multipleCodeBlocksKeepOrderAndEmptyProseIsDropped() {
        val blocks = NoteAnswerMarkdown.parse(
            "```js\nconst a = 1;\n```\n\n中间说明\n\n~~~bash\necho ok\n~~~\n"
        )
        assertEquals(3, blocks.size)
        assertEquals("js", (blocks[0] as NoteAnswerBlock.Code).language)
        assertEquals("const a = 1;", (blocks[0] as NoteAnswerBlock.Code).code)
        assertEquals("中间说明", (blocks[1] as NoteAnswerBlock.Prose).markdown)
        assertEquals("bash", (blocks[2] as NoteAnswerBlock.Code).language)
        assertEquals("echo ok", (blocks[2] as NoteAnswerBlock.Code).code)
        assertTrue((blocks[2] as NoteAnswerBlock.Code).complete)
    }

    @Test fun crlfAndEmptyInputAreHandled() {
        assertTrue(NoteAnswerMarkdown.parse("").isEmpty())
        assertTrue(NoteAnswerMarkdown.parse("\n\n  ").isEmpty())
        val blocks = NoteAnswerMarkdown.parse("说明\r\n```\r\nline1\r\n```")
        assertEquals(2, blocks.size)
        assertEquals("line1", (blocks[1] as NoteAnswerBlock.Code).code)
        assertEquals("", (blocks[1] as NoteAnswerBlock.Code).language)
    }

    @Test fun chineseBoldLeadersGetFlankingSpaces() {
        assertEquals(
            "**解释：** 有。古罗马",
            NoteAnswerMarkdown.normalizeEmphasis("**解释：**有。古罗马"),
        )
        assertEquals(
            "**示例：** 罗马帝国",
            NoteAnswerMarkdown.normalizeEmphasis("**示例：**罗马帝国"),
        )
        assertEquals(
            "这是 **“重点”**。",
            NoteAnswerMarkdown.normalizeEmphasis("这是**“重点”**。"),
        )
    }

    @Test fun alreadyValidEmphasisAndInlineCodeStayUnchanged() {
        assertEquals(
            "**解释：** 有。",
            NoteAnswerMarkdown.normalizeEmphasis("**解释：** 有。"),
        )
        assertEquals(
            "`**a：**b` 保持代码",
            NoteAnswerMarkdown.normalizeEmphasis("`**a：**b` 保持代码"),
        )
    }
}
