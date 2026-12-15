package com.meetingnotes.app.course

import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AcademicXlsxTest {
    private fun book(xml: String, second: Boolean = false): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun add(name: String, data: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(data.encodeToByteArray())
                zip.closeEntry()
            }
            add("xl/worksheets/sheet1.xml", xml)
            if (second) add("xl/worksheets/sheet2.xml", xml)
            add("xl/sharedStrings.xml", "<sst><si><r><t>高</t></r><r><t>数</t></r></si></sst>")
        }
        return out.toByteArray()
    }

    private fun sheet(cells: String) = "<worksheet><sheetData><row r='1'>$cells</row></sheetData></worksheet>"

    @Test fun readsTimesRichTextAndMissingCells() {
        val xml = """<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
            <row r="1"><c t="inlineStr"><is><t>课程</t></is></c><c r="E1" t="inlineStr"><is><t>结束</t></is></c></row>
            <row r="2"><c t="s"><v>0</v></c><c r="C2"><v>2.0</v></c><c><v>0.3333333333333333</v></c></row>
        </sheetData></worksheet>"""
        val rows = readAcademicXlsx(book(xml))
        assertEquals(listOf("课程", "", "", "", "结束"), rows.first())
        assertEquals(listOf("高数", "", "2", "08:00", ""), rows.last())
    }

    @Test fun rejectsAmbiguousOrExcessiveContent() {
        val ok = sheet("<c><v>1</v></c>")
        assertThrows(IllegalArgumentException::class.java) { readAcademicXlsx(book(ok, true)) }
        for (xml in listOf(
            sheet("<c><f>1+1</f><v>2</v></c>"), sheet("<c r='BM1'><v>1</v></c>"),
            sheet("<c t='s'><v>9</v></c>"), sheet("<c><v>1</v></c><mergeCell/>"),
            "<!DOCTYPE worksheet>" + ok, ok.replace("r='1'", "r='5002'"),
        )) assertThrows(IllegalArgumentException::class.java) { readAcademicXlsx(book(xml)) }
    }
}
