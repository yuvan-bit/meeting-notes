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
    val authorizedSource: Boolean = false,
    val uncertainIdentity: Boolean = false,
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
        "缴费|付款|选课|值日|收集|返校|请假|报销|汇报|查收|帮我|" +
        "考勤|帮忙|拿一下|带来|带回|带走|带好|请.{1,25}(前往|到|看|查)|我来|请.{1,8}前|请.{0,5}做"
    )
    private val finished = Regex("已(经)?(提交|完成|交了|交过|回复|报名|处理|发送)|完成了|报名成功|我(交|做|发|填)了|收到[了！!。]*$|不用回复")
    private val cancel = Regex("取消|不用(交|发|去|来|提交|参加|再)|无需|不必|暂停|停课|作废|撤销|不需要|不要(交|发|去|提交|报名)")
    private val revision = Regex("改到|改为|改成|调整到|调整为|推迟|延期|延后|提前至|更正|变更|换到")
    private val all = Regex("@所有人|@全体成员|全体|全班|全员|大家|每人|每位|每个(人|同学)|所有人|各位")
    private val explicitAll = Regex("@(?:所有人|全体成员)(?=$|[ ，,。:：、;；!！请记得])")
    private val optional = Regex("有意(向)?|有兴趣|自愿|有人愿意|谁(想|能|可以)|感兴趣|报名的同学|如有需要|是否有人")
    private val time = Regex("(?<![0-9])([01]?[0-9]|2[0-3])(?::([0-5][0-9])|[点时](半|[0-5]?[0-9]分?)?)(?![0-9])")
    private val quoted = Regex("引用|转发自|[「“\"]|聊天记录|^转发")
    private val reported = Regex("^(引用|转发自|聊天记录|转发[:： ]|[「“\"]|据说|听说|.{1,8}(说过|表示|提到)[:： ,，])")
    private val information = Regex(
        "^(?:@[^ @,、。:：]+[ ,，:：]+|大家[ ,，]*)*(?:建议|推荐|分享|讨论|探讨|宣传|活动预告|招募)|" +
        "(?:报名|提交|缴费|选课)(?:链接|说明|方式|指南|入口|须知|截止)|" +
        "(?:开放|开始|开启|启动)报名|报名(?:开放|开始|开启|启动)|欢迎.{0,10}(?:报名|参加)"
    )
    private val restrictedRole = Regex("组长|负责人|代表|班长|仅限")
    private val excludedRole = Regex("普通组员|组员|非组长|不是组长|非负责人|不是负责人")
    private val recipient = Regex("^(?:请|麻烦)?([一-龥]{2,4})[ ,，、:：]+(?:请|麻烦|记得|负责|明天|今天|今晚|后天|尽快|马上|提交|交|带)")
    private val collectiveNames = setOf("大家", "各位", "全班", "全体", "同学们", "所有人", "全体成员")
    private val sentenceOpenings = setOf("收到", "然后", "另外", "此外", "好的", "好吧", "注意", "提醒", "通知", "最后", "现在", "稍后", "到时")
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
        val names = profile.names.map(ChatText::normalize).filter { it.isNotBlank() }.distinct()
        // OCR tables are evaluated within a single physical row. An unrelated person's
        // instruction on the next row must not become the named person's task.
        val ocrRows = message.ocrRows.map(ChatText::normalize).filter { it.isNotBlank() }
        val personalRows = ocrRows.filter { row -> action.containsMatchIn(row) &&
            (names.any { exactRecipient(row, it, table = true) } ||
                (profile.authorizedSource && explicitAll.containsMatchIn(row))) }
        if (ocrRows.isNotEmpty() && personalRows.size != 1) return null
        val text = personalRows.singleOrNull() ?: ChatText.normalize(message.text)
        if (text.isBlank()) return null
        // Re-analysis of the same source event must respect completion, dismissal and edits.
        // Equal text on a different day is a different event and is deliberately not matched.
        if (existing.any { item ->
                message.clientMsgId in item.sourceClientMsgIds ||
                    (item.app == message.app && item.sourceTitle == message.title &&
                        item.originalPostedAt == message.postedAt && item.evidence.isNotBlank() &&
                        ChatText.normalize(item.evidence) == text)
            }) return null
        val posted = runCatching { Instant.parse(message.postedAt).atZone(zone) }.getOrNull()
        val due = deadline(text, posted.takeUnless { message.postedAtSource == "approx" })
        val mentioned = names.any { exactRecipient(text, it, table = ocrRows.isNotEmpty()) }
        val own = message.sender != null && message.sender in names
        val ownCommitment = own && Regex("我(来|负责|会|帮|去)").containsMatchIn(text)
        val group = profile.groups.sortedByDescending { it.length }.firstOrNull { it.isNotBlank() && text.contains(it) }
        val collective = all.containsMatchIn(text)
        val namedOthers = text.replace("@所有人", "").replace("@全体成员", "")
        if (!mentioned && !own && Regex("(?<![a-zA-Z0-9._-])@[^ @,、。]+").containsMatchIn(namedOthers)) return null
        val addressedName = recipient.find(text)?.groupValues?.get(1)
        if (!mentioned && !own && addressedName != null && addressedName !in collectiveNames &&
            addressedName !in sentenceOpenings && !relative.containsMatchIn(addressedName) &&
            !action.containsMatchIn(addressedName) && !finished.containsMatchIn(addressedName) &&
            profile.groups.none { it == addressedName }) return null
        if (!mentioned && !own && !profile.direct && group == null && profile.groups.any { Regex("第.{1,3}组").containsMatchIn(it) } &&
            Regex("第[一二三四五六七八九十0-9]+组").containsMatchIn(text)) return null
        val explicitRequest = Regex("请你|请大家|麻烦|帮我|你能|你要|请.{0,6}(交|确认|回复|补|查收)").containsMatchIn(text)
        val body = text.replace(Regex("^(?:@[^ @,、。:：]+[ ,，:：]+)+"), "")
        if ((finished.containsMatchIn(text) && !explicitRequest) || reported.containsMatchIn(body)) return null
        if (!ownCommitment && (optional.containsMatchIn(text) ||
                (information.containsMatchIn(text) && !explicitRequest))) return null
        if (!own && !mentioned && Regex("^我(来|会|负责|去|已经|帮你|准备|明天|今天|今晚|打算|下周|正在)").containsMatchIn(text) &&
            !explicitRequest) return null
        // A role used as the object (e.g. 联系负责人) does not restrict the recipient.
        val roleRestricted = text.contains("仅限") || restrictedRole.find(text)?.range?.first?.let { roleAt ->
            roleAt <= (action.find(text)?.range?.first ?: text.length)
        } == true
        val roleVerified = profile.groups.any { it.isNotBlank() && text.contains(it) &&
            restrictedRole.containsMatchIn(it) && !excludedRole.containsMatchIn(it) }
        if (!mentioned && !ownCommitment && roleRestricted && profile.groups.any { excludedRole.containsMatchIn(it) } &&
            !roleVerified) return null
        val reason = when {
            mentioned -> "消息点名了你"
            ownCommitment -> "你主动承诺了这件事"
            own -> null
            group != null -> "你属于" + group
            profile.direct -> "已标为私聊"
            profile.authorizedSource && explicitAll.containsMatchIn(text) && !roleRestricted -> "已授权会话明确通知所有人"
            collective && profile.everyone && !Regex("第.{1,3}组|组长|负责人|仅|只限|代表").containsMatchIn(text) -> "你已接收本群全员任务"
            else -> null
        }
        val changed = revision.containsMatchIn(text)
        val cancelled = cancel.containsMatchIn(text)
        if (changed || cancelled) {
            val targets = existing.filter { it.status == "open" && it.forMe && it.deletedAt == null && !it.manuallyEdited &&
                it.app == message.app && it.sourceTitle == message.title && it.sourceClientMsgIds.isNotEmpty() &&
                runCatching { Duration.between(Instant.parse(it.originalPostedAt ?: it.createdAt), Instant.parse(message.postedAt)).seconds in 0..7200 }.getOrDefault(false) }
            // A change without a live personal task is context, not a new task.
            if (targets.isEmpty() || (reason == null && (message.sender == null ||
                    targets.none { it.localSenderHash == ChatText.hash(message.sender) }))) return null
            if (!cancelled && targets.size == 1 && due.at != null && message.sender != null &&
                !quoted.containsMatchIn(text) &&
                targets.single().lastCorrectionAt?.let { last -> runCatching {
                    Instant.parse(message.postedAt).isAfter(Instant.parse(last))
                }.getOrDefault(false) } != false &&
                (relative.containsMatchIn(text) || dated.containsMatchIn(text) ||
                    runCatching { Instant.parse(targets.single().dueAt).atZone(zone).toLocalDate() == posted?.toLocalDate() }.getOrDefault(false)) &&
                targets.single().localSenderHash == ChatText.hash(message.sender) &&
                !message.possiblyTruncated && Regex("^(更正|推迟|改到|改为|改成|调整到|调整为|延期|延后|提前至)[ ,:]*([今明后天日晚上午下凌晨 ]*)[0-9]").containsMatchIn(text)) {
                return Decision("同一发送人更正时间", due, true, true, targets.single().id)
            }
            return Decision(if (cancelled) "你的原任务可能已取消，请核对" else "你的原任务有变化，请核对", due, false)
        }
        if (!action.containsMatchIn(text) || reason == null) return null
        val ambiguous = message.possiblyTruncated ||
            (profile.uncertainIdentity && !explicitAll.containsMatchIn(text)) ||
            (ocrRows.isNotEmpty() && (message.ocrConfidence ?: 0.0) < 0.92) ||
            quoted.containsMatchIn(text) ||
            (roleRestricted && !mentioned && !ownCommitment && !roleVerified)
        val confirmed = !ambiguous
        return Decision(if (confirmed) reason else reason + "，内容仍需核对", due, confirmed,
            confirmed && Regex("紧急|立刻|马上|尽快|速回").containsMatchIn(text))
    }

    private fun exactRecipient(text: String, name: String, table: Boolean): Boolean {
        if (name.isBlank()) return false
        val escaped = Regex.escape(name)
        if (Regex("@" + escaped + "(?=$|[ ，,。:：、;；请麻烦])").containsMatchIn(text) ||
            Regex("^" + escaped + "[ ，,。:：、]").containsMatchIn(text)) return true
        if (Regex("(?:^|[ ，,。:：、;；])" + escaped + "(?:请|负责|记得|务必)").containsMatchIn(text)) return true
        return table && Regex("(?:^|[ |,，、:：;；])" + escaped + "(?=$|[ |,，、:：;；])").containsMatchIn(text)
    }
}
