package com.meetingnotes.app.course

import kotlin.math.abs
import kotlin.math.roundToInt

internal class CourseImage(val w: Int, val h: Int) {
    init {
        require(w in 380..4096 && h in 240..40000 && w.toLong()*h <= 28_000_000) {
            "请使用清晰的教务列表原图，超过 2800 万像素时请裁去表格外的区域。"
        }
    }
    private val pixels = ByteArray(w*h*3)
    fun put(top: Int, row: IntArray, rows: Int) {
        var offset = top*w*3
        for (i in 0 until rows*w) {
            val color = row[i]
            pixels[offset++] = color.toByte()
            pixels[offset++] = (color ushr 8).toByte()
            pixels[offset++] = (color ushr 16).toByte()
        }
    }
    fun sample(x: Int, y: Int, channel: Int) = pixels[(y*w+x)*3+channel].toInt() and 255
    fun ink(x: Int, y: Int) = sample(x,y,1) < 145
    fun border(x: Int, y: Int) = sample(x,y,1) in 166..239 && abs(sample(x,y,2)-sample(x,y,0)) < 16
}

private data class Span(val top: Int, val bottom: Int) {
    val mid get() = (top+bottom)/2
    val height get() = bottom-top
}
private data class Line(val bounds: Span, val text: String)
private data class Section(val y: Int, val text: String)
private val dayNames = "一二三四五六日"
private const val INVALID_GRID = "未找到完整的星期、节次和课程信息三栏，请选择教务查询的“列表”长截图，保留表头和左右边框。"

private fun runs(start: Int, end: Int, gap: Int, match: (Int) -> Boolean): List<Span> = buildList {
    var first = -1
    var last = -1
    for (i in start until end) {
        if (!match(i)) continue
        if (first >= 0 && i-last > gap) { add(Span(first,last+1)); first = -1 }
        if (first < 0) first = i
        last = i
    }
    if (first >= 0) add(Span(first,last+1))
}

internal fun readAcademicGrid(image: CourseImage, recognize: (Int,Int,Int,Int) -> String): AcademicScreenshotTable {
    val w = image.w
    val h = image.h
    fun px(units: Int) = maxOf(1,(units*w/1156.0).roundToInt())
    val vertical = runs(0,w,px(3)) { x ->
        var hits = 0
        for (y in 0 until h step 4) if (image.border(x,y)) hits++
        hits*4 > h*.34
    }.filter { it.height < px(15) }.map { it.mid }
    val columns = vertical.windowed(4).firstOrNull { (a,b,c,d) ->
        a < w*.12 && b-a in px(70)..px(265) && c-b in px(52)..px(210) && d-c > w*.5
    } ?: throw IllegalArgumentException(INVALID_GRID)
    val (left,dayEnd,periodEnd,right) = columns
    fun cuts(x1: Int, x2: Int): List<Int> {
        val low=x1+px(8);val high=x2-px(8)
        return runs(0,h,px(2)) { y ->
            var hits=0
            for (x in low until high step 2) if(image.border(x,y)) hits++
            hits*2>(high-low)*.82
        }.filter { it.height<=px(12) }.map { it.mid }
    }
    val dayCuts=cuts(left,dayEnd)
    val sectionCuts=cuts(dayEnd,periodEnd)
    val courseCuts=cuts(periodEnd,right)
    val fullCuts = dayCuts.filter { y -> sectionCuts.any { abs(it-y) <= px(5) } && courseCuts.any { abs(it-y) <= px(5) } }
    require(fullCuts.size in 3..150 && courseCuts.size in 3..400) { INVALID_GRID }
    fun bands(from: Int,to: Int,top: Int,bottom: Int)=runs(top,bottom,px(6)) { y ->
        var count=0
        for(x in from until to) if(image.ink(x,y) && ++count>=px(3)) return@runs true
        false
    }.filter { it.height>=px(3) }
    var reads=0
    fun read(from: Int,to: Int,band: Span): String {
        var x1=to;var x2=from
        for(x in from until to) {
            var count=0
            for(y in band.top until band.bottom) if(image.ink(x,y)&&++count>=maxOf(1,px(2))) { x1=minOf(x1,x);x2=maxOf(x2,x);break }
        }
        if(x2<x1)return ""
        require(++reads<=1200){"截图内容过多，请裁去课表外的内容。"}
        return compactCell(recognize(maxOf(0,x1-px(7)),maxOf(0,band.top-px(8)),minOf(w,x2+px(8)),minOf(h,band.bottom+px(8))))
    }
    fun lines(from:Int,to:Int,top:Int,bottom:Int)=bands(from,to,top,bottom).map { Line(it,read(from,to,it)) }
    val header=fullCuts.zipWithNext().indexOfFirst { (a,b)->
        b-a in px(65)..px(335) && lines(left+px(8),dayEnd-px(8),a,b).any { it.text.contains("星期") }
    }
    require(header>=0){INVALID_GRID}
    val groups = fullCuts.drop(header+1).zipWithNext { a,b -> Span(a,b) }.takeWhile { group ->
        group.height >= px(140) && image.border(dayEnd,group.mid) && image.border(periodEnd,group.mid)
    }
    require(groups.size in 1..7){INVALID_GRID}
    fun dayNumber(group:Span):Int? {
        val from=left+px(9);val to=dayEnd-px(19)
        val glyphs=bands(from,to,group.top,group.bottom)
        if(glyphs.isEmpty()) return null
        if(glyphs.size==1) {
            val value=read(from,to,glyphs.first()).replace('天','日')
            return Regex("(?:星期|周)([一二三四五六日])").find(value)?.let { dayNames.indexOf(it.groupValues[1])+1 }
        }
        val last = glyphs.drop(2)
        if (last.isEmpty()) return null
        if (last.size<=3 && last.all { it.height<=px(9) }) return last.size
        val glyph = read(from,to,Span(last.first().top,last.last().bottom)).replace('天','日')
        return dayNames.indexOf(glyph).takeIf { glyph.length==1&&it>=0 }?.plus(1)
    }
    val numbers=groups.map(::dayNumber)
    val warnings=linkedSetOf<String>()
    val cells=mutableListOf<List<String>>()
    var pending=false
    val sectionPattern=Regex("[0-9]{1,2}(?:-[0-9]{1,2})?")
    for((index,group) in groups.withIndex()) {
        val lower=(numbers.take(index).lastOrNull { it!=null } ?: 0)+1
        val upper=(numbers.drop(index+1).firstOrNull { it!=null } ?: 8)-1
        val day=numbers[index]?:if(lower==upper)lower else null
        val name=day?.let { "周"+dayNames[it-1] }.orEmpty()
        if(numbers[index]==null)warnings.add(if(day!=null)"第 "+(index+1)+" 组星期缺失，按顺序推为$name，请核对。" else "第 "+(index+1)+" 组星期不清，请补全。")
        require(day == null || day in lower..upper) { "星期顺序异常，请检查长截图拼接是否重复。" }
        // Boundaries belong to the period column. One period can cover several course rows.
        val boundaries = listOf(group.top) + sectionCuts.filter { it>group.top+px(8) && it<group.bottom-px(8) } + group.bottom
        for ((a,b) in boundaries.zipWithNext()) {
            val labels = lines(dayEnd+px(11),periodEnd-px(15),a,b)
            val sections = mutableListOf<Section>()
            var j = 0
            while (j<labels.size) {
                val first = labels[j++]
                var text = first.text.replace(Regex("[~—–至]"),"-")
                var center = first.bounds.mid
                if (text.endsWith('-') && j<labels.size) {
                    val last = labels[j++]
                    text += last.text
                    center = (center+last.bounds.mid)/2
                }
                sections.add(Section(center,text.takeIf { sectionPattern.matches(it) }.orEmpty()))
            }
            if (sections.isEmpty() || sections.any { it.text.isEmpty() }) warnings.add("$name 有节次不清，请补全。")
            if (sections.size>1) warnings.add("$name 有拼接断行，已按节次顺序分组，请核对。")
            val details = lines(periodEnd+px(17),right-px(54),a,b)
            val weekRows = details.indices.filter { Regex("周数|周次|教学周").containsMatchIn(details[it].text) }
            val separators = courseCuts.filter { it>a+px(8) && it<b-px(8) }
            if (weekRows.size < separators.size+1) warnings.add("$name 有课程未读到周次，请对照原图补录。")
            // A stitched screenshot can drop a border and a title. Use the next section's
            // first week line and mark the group for review, never borrow a neighbouring title.
            val splitAt = sections.drop(1).map { next ->
                weekRows.drop(1).lastOrNull { details[it].bounds.mid <= next.y } ?: -1
            }
            val unclear = splitAt.any { it<0 } || splitAt.distinct().size != splitAt.size
            if (unclear) warnings.add("$name 节次边界不清，请补全。")
            val starts = (listOf(0)+separators.map { edge -> details.indexOfFirst { it.bounds.top>edge } }+
                splitAt.map { n -> if (n>0 && details[n-1].text.none { it==':' || it=='☆' } && details[n-1].text.length in 2..32) n-1 else n })
                .filter { it>=0 }.distinct().sorted()+details.size
            for ((start,end) in starts.zipWithNext()) {
                val content = details.subList(start,end)
                if (content.isEmpty()) continue
                val firstWeek = weekRows.firstOrNull { it in start until end } ?: start
                val section = if (unclear) "" else sections.getOrNull(splitAt.count { it<=firstWeek })?.text.orEmpty()
                cells += listOf(name,section,content.joinToString("\n") { it.text })
            }
            if (!pending) {
                var red = 0
                outer@ for (y in a until b step 2) for (x in periodEnd until right step 2) {
                    if (image.sample(x,y,2)>170 && image.sample(x,y,0)<110 && image.ink(x,y) && ++red>px(35)) {
                        pending=true; break@outer
                    }
                }
            }
        }
    }
    if(pending)warnings.add("含红色待筛选课程，请删除未选中的课程。")
    val footer=groups.last().bottom
    val other=lines(left+px(8),minOf(w,left+px(335)),footer,minOf(h,footer+px(165))).any{Regex("其[它他]课程").containsMatchIn(it.text)}
    val parsed=parsePortalCells(cells,other)
    return parsed.copy(warnings=warnings.toList()+parsed.warnings)
}
