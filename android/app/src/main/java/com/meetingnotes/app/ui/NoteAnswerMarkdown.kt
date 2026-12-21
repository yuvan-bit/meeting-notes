package com.meetingnotes.app.ui

/** Renders answer Markdown as prose blocks and separately copyable fenced code blocks. */
sealed interface NoteAnswerBlock {
    data class Prose(val markdown: String) : NoteAnswerBlock
    data class Code(val language: String, val code: String, val complete: Boolean) : NoteAnswerBlock
}

object NoteAnswerMarkdown {
    private val fencePattern = Regex("^(`{3,}|~{3,})(.*)$")
    private val boldPattern = Regex("\\*\\*([^*\\n]+?)\\*\\*")

    /**
     * CommonMark only recognizes ** emphasis when its delimiter runs are flanking.
     * Chinese punctuation next to CJK letters (for example **解释：**有) fails that rule
     * and leaks literal asterisks. Add a harmless separating space only where needed.
     */
    fun normalizeEmphasis(markdown: String): String {
        if (markdown.indexOf("**") < 0) return markdown
        val result = boldPattern.replace(markdown) { match ->
            val inner = match.groupValues[1]
            if (inner.isBlank() || inner.first().isWhitespace() || inner.last().isWhitespace()) return@replace match.value
            val start = match.range.first
            val end = match.range.last + 1
            if (insideInlineCode(markdown, start)) return@replace match.value
            val before = markdown.getOrNull(start - 1)
            val after = markdown.getOrNull(end)
            val openFlanks = !isMarkdownPunctuation(inner.first()) ||
                before == null || before.isWhitespace() || isMarkdownPunctuation(before)
            val closeFlanks = !isMarkdownPunctuation(inner.last()) ||
                after == null || after.isWhitespace() || isMarkdownPunctuation(after)
            val prefix = if (!openFlanks && before != null && !before.isWhitespace()) " " else ""
            val suffix = if (!closeFlanks && after != null && !after.isWhitespace()) " " else ""
            prefix + match.value + suffix
        }
        return result
    }

    private fun insideInlineCode(text: String, index: Int): Boolean {
        val lineStart = text.lastIndexOf('\n', index - 1) + 1
        var ticks = 0
        for (position in lineStart until index) {
            if (text[position] == '`') ticks += 1
        }
        return ticks % 2 == 1
    }

    private fun isMarkdownPunctuation(char: Char): Boolean {
        if (char.isWhitespace()) return false
        return when (Character.getType(char)) {
            Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.MATH_SYMBOL.toInt(),
            Character.CURRENCY_SYMBOL.toInt(),
            Character.MODIFIER_SYMBOL.toInt(),
            Character.OTHER_SYMBOL.toInt() -> true
            else -> char in "!\"#$%&'()*+,-./:;<=>?@[\\]^_`{|}~"
        }
    }

    fun parse(markdown: String): List<NoteAnswerBlock> {
        if (markdown.isEmpty()) return emptyList()
        val lines = markdown.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val blocks = mutableListOf<NoteAnswerBlock>()
        val prose = StringBuilder()
        val code = StringBuilder()
        var inCode = false
        var fenceChar = '`'
        var fenceLength = 0
        var language = ""

        fun flushProse() {
            val text = prose.toString().trim('\n')
            prose.clear()
            if (text.isNotBlank()) blocks += NoteAnswerBlock.Prose(text)
        }

        fun flushCode(complete: Boolean) {
            var text = code.toString()
            if (text.endsWith('\n')) text = text.dropLast(1)
            code.clear()
            blocks += NoteAnswerBlock.Code(language = language, code = text, complete = complete)
        }

        for (line in lines) {
            val trimmedStart = line.trimStart(' ', '\t')
            if (!inCode) {
                val match = fencePattern.matchEntire(trimmedStart)
                if (match != null) {
                    flushProse()
                    val fence = match.groupValues[1]
                    fenceChar = fence.first()
                    fenceLength = fence.length
                    val info = match.groupValues[2].trim()
                    language = info.substringBefore(' ').substringBefore('\t').take(24)
                    inCode = true
                    continue
                }
                prose.append(line).append('\n')
            } else {
                val fenceRun = trimmedStart.takeWhile { it == fenceChar }
                val trailing = trimmedStart.substring(fenceRun.length)
                if (fenceRun.length >= fenceLength && trailing.isBlank()) {
                    flushCode(complete = true)
                    inCode = false
                } else {
                    code.append(line).append('\n')
                }
            }
        }
        if (inCode) flushCode(complete = false) else flushProse()
        return blocks
    }
}
