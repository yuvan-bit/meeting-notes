package com.meetingnotes.app.personal

import java.time.LocalDate

data class DailyReading(val text: String, val author: String, val source: String, val meaning: String)

/** Public-domain classics with named sources. Selection follows the device's local day, offline. */
object DailyReadings {
    val entries: List<DailyReading> = listOf(
        DailyReading("学而时习之，不亦说乎？", "孔子", "《论语·学而》", "学到的知识常常温习并实践，也是一种快乐。"),
        DailyReading("温故而知新，可以为师矣。", "孔子", "《论语·为政》", "回顾旧知识，并从中得到新的理解，才能更好地分享所学。"),
        DailyReading("知之为知之，不知为不知，是知也。", "孔子", "《论语·为政》", "清楚自己知道什么，也坦诚承认未知，是求知的智慧。"),
        DailyReading("三人行，必有我师焉。", "孔子", "《论语·述而》", "身边的人总有值得学习之处，留心观察，彼此取长补短。"),
        DailyReading("岁寒，然后知松柏之后凋也。", "孔子", "《论语·子罕》", "经历寒冷才看见松柏的坚韧，困难也让坚持显出分量。"),
        DailyReading("不积跬步，无以至千里；不积小流，无以成江海。", "荀子", "《荀子·劝学》", "长远的进步来自每一个小步，把今天可以做的事做好。"),
        DailyReading("纸上得来终觉浅，绝知此事要躬行。", "陆游", "《冬夜读书示子聿》", "书本上的理解还需亲身实践，动手做过，认识才更深。"),
        DailyReading("问渠那得清如许？为有源头活水来。", "朱熹", "《观书有感·其一》", "不断吸收新知识、勤于思考，理解才能保持清明。"),
        DailyReading("会当凌绝顶，一览众山小。", "杜甫", "《望岳》", "向着高处一步步攀登，视野也会随努力而展开。"),
        DailyReading("长风破浪会有时，直挂云帆济沧海。", "李白", "《行路难·其一》", "即使眼前受阻，也可以保有信心，继续寻找前行的时机。"),
        DailyReading("千磨万击还坚劲，任尔东西南北风。", "郑燮", "《竹石》", "像扎根岩石的竹子，面对变化与挫折仍守住自己的方向。"),
        DailyReading("山重水复疑无路，柳暗花明又一村。", "陆游", "《游山西村》", "看似走到尽头时，继续探索，也许会遇见新的转机。"),
        DailyReading("欲穷千里目，更上一层楼。", "王之涣", "《登鹳雀楼》", "想看得更远，就再向上迈一步；学习也需要不断拓展视角。"),
        DailyReading("海内存知己，天涯若比邻。", "王勃", "《送杜少府之任蜀州》", "有相互理解的朋友，即使相隔遥远，心意仍可以亲近。"),
    )

    fun forDate(date: LocalDate): DailyReading = entries[Math.floorMod(date.toEpochDay(), entries.size.toLong()).toInt()]
}
