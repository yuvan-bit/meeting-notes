package com.meetingnotes.app.ui

/** Renders answer Markdown as prose blocks and separately copyable fenced code blocks. */
sealed interface NoteAnswerBlock {
    data class Prose(val markdown: String) : NoteAnswerBlock
    data class Code(val language: String, val code: String, val complete: Boolean) : NoteAnswerBlock
}

object NoteAnswerMarkdown {
    private val fencePattern = Regex("^(`{3,}|~{3,})(.*)$")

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
