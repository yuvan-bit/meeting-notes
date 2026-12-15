package com.meetingnotes.app.course

import java.io.ByteArrayOutputStream
import java.io.StringReader
import java.util.Locale
import java.util.zip.ZipInputStream
import javax.xml.parsers.SAXParserFactory
import kotlin.math.abs
import kotlin.math.roundToInt
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

private const val BAD_XLSX = "无法读取 Excel，请导出单张 XLSX 课程明细表或复制表格。"
private const val SIZE_ERROR = "Excel 过大，请只保留课程明细，最多 5000 条、64 列。"
private const val ONE_SHEET = "Excel 含多个工作表，请单独导出含整学期课程的工作表。"
private const val VALUES_ONLY = "请将公式、合并单元格或错误值转换为普通明细后再导入。"

internal fun readAcademicXlsx(bytes: ByteArray): List<List<String>> {
    require(bytes.size <= 2 * 1024 * 1024) { SIZE_ERROR }
    try {
        var sheet: ByteArray? = null
        var strings: ByteArray? = null
        var total = 0
        var parts = 0
        val buffer = ByteArray(8192)
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                require(++parts <= 512) { SIZE_ERROR }
                val path = entry.name
                val worksheet = path.startsWith("xl/worksheets/") && path.endsWith(".xml")
                val shared = path == "xl/sharedStrings.xml"
                if (worksheet) require(sheet == null) { ONE_SHEET }
                if (shared) require(strings == null) { BAD_XLSX }
                val out = if (worksheet || shared) ByteArrayOutputStream() else null
                while (true) {
                    val n = zip.read(buffer)
                    if (n < 0) break
                    total += n
                    require(total <= 16 * 1024 * 1024) { SIZE_ERROR }
                    out?.write(buffer, 0, n)
                }
                if (worksheet) sheet = out!!.toByteArray()
                if (shared) strings = out!!.toByteArray()
            }
        }
        val reader = AcademicXml()
        strings?.let { reader.read(it, true) }
        reader.read(requireNotNull(sheet) { BAD_XLSX }, false)
        require(reader.rows.isNotEmpty()) { "Excel 中未找到课程明细。" }
        val width = reader.rows.maxOf { it.size }
        return reader.rows.map { it + List(width - it.size) { "" } }
    } catch (e: IllegalArgumentException) {
        if (e.message in listOf(BAD_XLSX, SIZE_ERROR, ONE_SHEET, VALUES_ONLY)) throw e
        throw IllegalArgumentException(BAD_XLSX)
    } catch (_: Exception) {
        throw IllegalArgumentException(BAD_XLSX)
    }
}

private class AcademicXml : DefaultHandler() {
    val rows = mutableListOf<List<String>>()
    private val strings = mutableListOf<String>()
    private var row: MutableList<String>? = null
    private var rowNumber = 0
    private var shared = false
    private var type: String? = null
    private var recording = false
    private var depth = 0
    private var chars = 0
    private val text = StringBuilder()
    private val coord = Regex("([A-Z]{1,2})([0-9]{1,4})")

    fun read(bytes: ByteArray, stringsOnly: Boolean) {
        shared = stringsOnly
        // Pass exactly the checked characters to SAX so an encoding declaration cannot bypass the DTD check.
        val xml = bytes.decodeToString(throwOnInvalidSequence = true).removePrefix("\uFEFF")
        require('<' == xml.trimStart().firstOrNull() && "<!DOCTYPE" !in xml && "<!ENTITY" !in xml && '\u0000' !in xml) { BAD_XLSX }
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        factory.newSAXParser().parse(InputSource(StringReader(xml)), this)
    }

    override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw IllegalArgumentException(BAD_XLSX)

    override fun startElement(uri: String, local: String, qName: String, a: Attributes) {
        require(++depth <= 48) { SIZE_ERROR }
        if (depth == 1) require(local == (if (shared) "sst" else "worksheet")) { BAD_XLSX }
        when (local) {
            "si" -> { require(shared) { BAD_XLSX }; text.clear() }
            "row" -> {
                require(!shared && row == null) { BAD_XLSX }
                val at = a.getValue("r")?.toInt() ?: rowNumber + 1
                require(at > rowNumber && at <= 5001) { SIZE_ERROR }
                rowNumber = at
                row = mutableListOf()
            }
            "c" -> {
                val current = requireNotNull(row) { BAD_XLSX }
                require(type == null) { BAD_XLSX }
                a.getValue("r")?.let { ref ->
                    val match = requireNotNull(coord.matchEntire(ref)) { SIZE_ERROR }
                    val col = match.groupValues[1].fold(0) { n, c -> n * 26 + (c - 'A') + 1 }
                    require(col > current.size && col <= 64 && match.groupValues[2].toInt() == rowNumber) { SIZE_ERROR }
                    while (current.size < col - 1) current.add("")
                }
                require(current.size < 64) { SIZE_ERROR }
                type = a.getValue("t") ?: "n"
                text.clear()
            }
            "v", "t" -> recording = shared || type != null
            "f", "mergeCell", "rPh" -> throw IllegalArgumentException(VALUES_ONLY)
        }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
        if (!recording) return
        require(text.length + length <= 512) { SIZE_ERROR }
        text.append(ch, start, length)
    }

    override fun endElement(uri: String, local: String, qName: String) {
        depth--
        when (local) {
            "v", "t" -> recording = false
            "si" -> {
                require(strings.size < 64000) { SIZE_ERROR }
                strings.add(text.toString().trim())
            }
            "c" -> {
                val raw = text.toString().trim()
                val value = when (type) {
                    "s" -> strings.getOrNull(raw.toInt()) ?: throw IllegalArgumentException(BAD_XLSX)
                    "inlineStr", "str" -> raw
                    "n" -> numeric(raw)
                    else -> throw IllegalArgumentException(VALUES_ONLY)
                }
                chars += value.length
                require(chars <= 2 * 1024 * 1024) { SIZE_ERROR }
                requireNotNull(row).add(value)
                type = null
            }
            "row" -> {
                val cells = requireNotNull(row).dropLastWhile { it.isBlank() }
                if (cells.isNotEmpty()) rows.add(cells)
                row = null
            }
        }
    }

    private fun numeric(raw: String): String {
        if (raw.isEmpty()) return ""
        val value = raw.toDouble()
        require(value.isFinite()) { BAD_XLSX }
        if (value > 0 && value < 1) {
            val minutes = (value * 1440).roundToInt()
            if (minutes in 0..1439 && abs(value * 1440 - minutes) < 0.00001) {
                return String.format(Locale.ROOT, "%02d:%02d", minutes / 60, minutes % 60)
            }
        }
        return raw.replace(Regex("\\.0+$"), "")
    }
}
