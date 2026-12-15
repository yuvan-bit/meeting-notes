package com.meetingnotes.app.course

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class AcademicScreenshotTest {
    @Test fun extractsScreenshotRowsAndWarnsAboutUnscheduledCourses() {
        val result=parsePortalCells(listOf(
            listOf("星期一","1-4","示例甲\n兰周数：第9周校区:主校区\n上课地点：A-101\n教师：李明甲☆教学班：示例甲-0001"),
            listOf("星期二","5-6","示例乙\n周数：5-8周,14-16周\n上课地点：1-604")),true)
        val rows=splitAcademicText(result.csv)
        assertEquals(listOf("课程","星期","周次","节次","地点","教师"),rows.first())
        assertEquals(listOf("示例甲","周一","9","1-4","A-101","李明甲"),rows[1])
        assertEquals(listOf("示例乙","周二","5-8,14-16","5-6","1-604",""),rows[2])
        assertTrue(result.warnings.any { it.contains("其他课程") })
        assertEquals(8,importAcademic(result.csv.encodeToByteArray(),"2026-09-07","18",(8..19).joinToString("\n"){ "$it:00-$it:45" }).rows.size)
    }
    @Test fun rejectsUnrelatedImagesBeforeRunningOcr(){
        val failure=runCatching{readAcademicGrid(CourseImage(500,800)){_,_,_,_->error("unreachable")}}.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }
    @Test fun bundledRecognizerWorksOffline(){
        val image=CourseImage(500,500);image.put(0,IntArray(500*500){-1},500)
        AcademicTextRecognizer(File("src/main/assets/"+OCR_MODEL).readBytes(), File("src/main/assets/ocr/characters.txt").readText()).use{assertTrue(it.read(image,0,0,120,48).length<5)}
    }
    @Test fun optInLocalScreenshotReplay(){
        val path=System.getenv("COURSE_SCREENSHOT")?:return
        val source = Class.forName("javax.imageio.ImageIO").getMethod("read", File::class.java).invoke(null, File(path))
        val type = source.javaClass
        val width = type.getMethod("getWidth").invoke(source) as Int
        val height = type.getMethod("getHeight").invoke(source) as Int
        val getRgb = type.methods.first { it.name == "getRGB" && it.parameterCount == 7 }
        val image = CourseImage(width, height)
        repeat(height) { y -> image.put(y,getRgb.invoke(source,0,y,width,1,null,0,width) as IntArray,1) }
        type.getMethod("flush").invoke(source)
        val result=AcademicTextRecognizer(File("src/main/assets/"+OCR_MODEL).readBytes(), File("src/main/assets/ocr/characters.txt").readText()).use{r->readAcademicGrid(image){l,t,right,b->r.read(image,l,t,right,b)}}
        val rows=splitAcademicText(result.csv).drop(1)
        println("Rows="+rows.size+", weekdays="+rows.map{it[1]}.distinct().size+", incomplete="+rows.count{it.take(4).any(String::isBlank)}+", warnings="+result.warnings.size)
        println("Field completion title/location/teacher="+(0..2).map{ix->rows.count{it[listOf(0,4,5)[ix]].isNotBlank()}})
        println(result.warnings)
        println(rows.map { listOf(it[0].length,it[1],it[2],it[3],it[4].length,it[5].length) })
        val term=importAcademic(result.csv.encodeToByteArray(),"2026-09-07","18",(8..19).joinToString("\n"){ "$it:00-$it:45" })
        println("Expanded occurrences="+term.rows.size)
        assertTrue(rows.isNotEmpty());assertTrue(rows.none{it.take(4).any(String::isBlank)})
    }
}
