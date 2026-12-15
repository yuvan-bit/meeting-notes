package com.meetingnotes.app.personal

import com.meetingnotes.app.data.TodoItem
import com.meetingnotes.app.data.chat.CapturedMessage
import com.meetingnotes.app.data.chat.ChatText
import java.time.*

/** Matching never widens the notification allowlist. Empty profiles treat chats as groups. */
data class Identity(
    val names: List<String> = emptyList(),
    val groups: List<String> = emptyList(),
    val direct: Boolean = false,
    val everyone: Boolean = false,
)

data class Deadline(val text: String = "", val at: String? = null, val date: String? = null) {
    val precision get() = if (at != null) "datetime" else if (date != null) "date" else "none"
}

data class Decision(
    val reason: String,
    val time: Deadline,
    val confirmed: Boolean,
    val urgent: Boolean = false,
    val changeId: String? = null,
)

object PersonalRules {
    private val action = Regex(
        "提交|上交|交[一给到份个下]|带证件|选一|报备|发来|取件|记账|带.{0,4}卡|答辩|报到|出发|回我|速回|审核|" +
        "请查|签收|到会|填写|上课|演示|值班|登记|接送|验收|预约|交费|缴纳|还书|借书|培训|" +
        "整理|写完|查阅|测试|补充|修改|填一下|修订|选一个|交.{0,6}(报告|作业|表|材料|文件)|发给|发我|" +
        "发一|发.{0,6}(给我|过来)|回复|答复|确认|参加|出席|到场|带上|记得带|领取|签[字到]|报名|填报|接龙|" +
        "打卡|完成|准备|负责|安排|上传|打印|核对|反馈|转发|补交|开会|携带|集合|联系|处理|" +
        "提醒|记得|作业|请你|麻烦你|缴费|付款|选课|值日|截止|收集|返校|请假|报销|汇报|查收|帮我|" +
        "考勤|考试|帮忙|拿一下|带来|带回|带走|带好|请.{1,25}(前往|到|看|查)|我来|请.{1,8}前|请.{0,5}做"
    )
    private val finished = Regex("已(经)?(提交|完成|交了|交过|回复|报名|处理|发送)|我(交|做|发|填)了|收到[了！!。]*$|不用回复")
    private val cancel = Regex("取消|不用(交|发|去|来|提交|参加|再)|无需|不必|暂停|停课|作废|撤销|不需要|不要(交|发|去|提交|报名)")
    private val revision = Regex("改到|改为|改成|调整到|调整为|推迟|延期|延后|提前至|更正|变更|换到")
    private val all = Regex("@所有人|@全体成员|全体|全班|全员|大家|每人|每位|每个(人|同学)|所有人|各位")
    private val optional = Regex("有意(向)?|自愿|有人愿意|谁(想|能|可以)|感兴趣|报名的同学|如有需要|是否有人")
    private val time = Regex("(?<![0-9])([01]?[0-9]|2[0-3])(?::([0-5][0-9])|[点时](半|[0-5]?[0-9]分?)?)(?![0-9])")
    private val quoted = Regex("引用|转发自|[「“\"]|聊天记录|^转发")
    private val relative = Regex("大后天|后天|明天|明早|明晚|明日|今天|今日|今早|今晚|今晚前")
    private val dated = Regex("(?:(20[0-9]{2})[年/-])?([01]?[0-9])[月/-]([0-3]?[0-9])[日号]?")
    private val uncertain = Regex("下周|本周|周[一二三四五六日天]|星期|月底|下月|下个月|昨天|前天|上周|工作日|礼拜|每天|每月")

    // Keep the source in evidence. A corrected alarm must not repeat an obsolete time in its title.
    fun taskTitle(raw: String, deadline: Deadline): String {
        val text = ChatText.normalize(raw)
        if (deadline.at == null && deadline.date == null) return text.take(100)
        val plain = text.replace(dated, "").replace(relative, "").replace(time, "")
            .replace(Regex("凌晨|早上|上午|中午|下午|傍晚|晚上"), "")
            .replace(Regex("(^| )前(?!往|台|面)"), " ").trim(' ', ',', ':', '。')
        return ChatText.normalize(plain).ifBlank { "核对日程" }.take(100)
    }

    fun deadline(raw: String, posted: ZonedDateTime?): Deadline {
        val text = ChatText.normalize(raw)
        val clock = time.findAll(text).toList()
        if (Regex("[0-9]+[点时][0-9]*[一二三四五六七八九十]分|[0-9]+小时后|[0-9]+分钟后|[0-9]+点[一三]刻|[0-9]+点[0-9]+[元折]|[0-9]号(?!楼)").containsMatchIn(text) && !dated.containsMatchIn(text)) return Deadline()
        val rel = relative.find(text)?.value
        val fixed = dated.find(text)?.groupValues
        val label = listOfNotNull(rel ?: dated.find(text)?.value ?: uncertain.find(text)?.value,
            Regex("凌晨|早上|上午|中午|下午|傍晚|晚上|下班前").find(text)?.value,
            clock.firstOrNull()?.value).joinToString("").take(80)
        if (posted == null || uncertain.containsMatchIn(text) || clock.size > 1 ||
            relative.findAll(text).count() > 1 || dated.findAll(text).count() > 1 ||
            (fixed != null && rel != null)) return Deadline(label)
        val day = if (fixed != null) {
            runCatching { LocalDate.of(fixed[1].toIntOrNull() ?: posted.year, fixed[2].toInt(), fixed[3].toInt()) }
                .getOrNull() ?: return Deadline(label)
        } else posted.toLocalDate().plusDays(when (rel) {
            "明天", "明日", "明早", "明晚" -> 1L
            "后天" -> 2L
            "大后天" -> 3L
            else -> 0L
        })
        val parts = clock.singleOrNull()?.groupValues ?: return Deadline(label,
            date = if (rel != null || fixed != null) day.toString() else null)
        var h = parts[1].toInt()
        if (h in 1..11 && Regex("下午|晚上|傍晚|今晚|明晚").containsMatchIn(text)) h += 12
        if (h == 12 && text.contains("凌晨")) h = 0
        if (h in 1..3 && text.contains("中午")) h += 12
        val m = parts[2].toIntOrNull() ?: if (parts[3] == "半") 30 else parts[3].removeSuffix("分").toIntOrNull() ?: 0
        if (m !in 0..59) return Deadline(label)
        val due = day.atTime(h, m).atZone(posted.zone)
        if (fixed == null && rel == null && due.isBefore(posted)) return Deadline(label)
        return Deadline(label, due.toInstant().toString())
    }

    fun evaluate(message: CapturedMessage, profile: Identity, existing: List<TodoItem>, zone: ZoneId = ZoneId.systemDefault()): Decision? {
        val text = ChatText.normalize(message.text)
        if (text.isBlank()) return null
        val posted = runCatching { Instant.parse(message.postedAt).atZone(zone) }.getOrNull()
        val due = deadline(text, posted.takeUnless { message.postedAtSource == "approx" })
        val mentioned = profile.names.any { name -> name.isNotBlank() && (
            Regex("@" + Regex.escape(name) + "(?=$|[ ，,。:、请麻烦])").containsMatchIn(text) ||
            Regex("^" + Regex.escape(name) + "[ ，,。:、]").containsMatchIn(text)) }
        val own = message.sender != null && message.sender in profile.names
        val group = profile.groups.sortedByDescending { it.length }.firstOrNull { it.isNotBlank() && text.contains(it) }
        val collective = all.containsMatchIn(text)
        val namedOthers = text.replace("@所有人", "").replace("@全体成员", "")
        if (!mentioned && !own && Regex("(?<![a-zA-Z0-9._-])@[^ @,、。]+").containsMatchIn(namedOthers)) return null
        if (!mentioned && !own && !profile.direct && group == null && profile.groups.any { Regex("第.{1,3}组").containsMatchIn(it) } &&
            Regex("第[一二三四五六七八九十0-9]+组").containsMatchIn(text)) return null
        val changed = revision.containsMatchIn(text)
        val cancelled = cancel.containsMatchIn(text)
        if (changed || cancelled) {
            val targets = existing.filter { it.status == "open" && it.forMe && it.deletedAt == null &&
                it.app == message.app && it.sourceTitle == message.title && it.sourceClientMsgIds.isNotEmpty() &&
                runCatching { Duration.between(Instant.parse(it.originalPostedAt ?: it.createdAt), Instant.parse(message.postedAt)).seconds in 0..7200 }.getOrDefault(false) }
            if (!cancelled && targets.size == 1 && due.at != null && message.sender != null &&
                !targets.single().manuallyEdited && !quoted.containsMatchIn(text) &&
                targets.single().lastCorrectionAt?.let { last -> runCatching {
                    Instant.parse(message.postedAt).isAfter(Instant.parse(last))
                }.getOrDefault(false) } != false &&
                (relative.containsMatchIn(text) || dated.containsMatchIn(text) ||
                    runCatching { Instant.parse(targets.single().dueAt).atZone(zone).toLocalDate() == posted?.toLocalDate() }.getOrDefault(false)) &&
                targets.single().localSenderHash == ChatText.hash(message.sender) &&
                !message.possiblyTruncated && Regex("^(更正|推迟|改到|改为|改成|调整到|调整为|延期|延后|提前至)[ ,:]*([今明后天日晚上午下凌晨 ]*)[0-9]").containsMatchIn(text)) {
                return Decision("同一发送人更正时间", due, true, true, targets.single().id)
            }
            return Decision(if (cancelled) "可能已取消，请核对原任务" else "日程变化，请核对原任务", due, false)
        }
        val explicitRequest = Regex("请你|请大家|麻烦|帮我|你能|你要|请.{0,6}(交|确认|回复|补|查收)").containsMatchIn(text)
        if ((finished.containsMatchIn(text) && !explicitRequest) || !action.containsMatchIn(text)) return null
        if (!own && !mentioned && Regex("^我(来|会|负责|去|已经|帮你|准备|明天|今天|今晚|打算|下周|正在)").containsMatchIn(text) &&
            !explicitRequest) return null
        val reason = when {
            mentioned -> "消息点名了你"
            own && Regex("我(来|负责|会|帮|去)").containsMatchIn(text) -> "你主动承诺了这件事"
            own -> return null
            group != null -> "你属于" + group
            profile.direct -> "已标为私聊"
            collective && profile.everyone && !Regex("第.{1,3}组|组长|负责人|仅|只限|代表").containsMatchIn(text) -> "你已接收本群全员任务"
            else -> null
        }
        val ambiguous = message.possiblyTruncated ||
            (!mentioned && Regex("^(请)?[小老][一-龥]{1,2}[ ,、:]").containsMatchIn(text)) || optional.containsMatchIn(text) ||
            quoted.containsMatchIn(text) ||
            (Regex("组长|负责人|代表|仅限").containsMatchIn(text) && !mentioned && group?.let { Regex("组长|负责人|代表").containsMatchIn(it) } != true)
        val confirmed = reason != null && !ambiguous
        return Decision(if (confirmed) reason!! else "需核对是否由你办理", due, confirmed,
            confirmed && Regex("紧急|立刻|马上|尽快|速回").containsMatchIn(text))
    }
}
