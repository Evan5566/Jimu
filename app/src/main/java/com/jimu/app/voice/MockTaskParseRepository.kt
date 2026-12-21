package com.jimu.app.voice

import java.time.Clock
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters

/** 本地待办规则。保留原文由上层核对，时间不完整时不自动安排默认闹钟。 */
class MockTaskParseRepository(private val clock: Clock = Clock.systemDefaultZone()) : TaskParseRepository {
    private val separators = Regex("[，,。；;！!？?\\n]+|然后|顺便|并且|以及")
    private val contextOnly = Regex("昨天|昨晚|前天|已经|刚刚|刚才|解决了|完成了|尽量|希望|偏好|习惯是")
    private val number = "[零〇一二两三四五六七八九十\\d]+"
    private val relative = Regex("($number)\\s*个?(小时|分钟|天)后")
    private val dateToken = Regex("大后天|后天|今天|今日|今[早晚]|明天|明[早晚]|[本下这]?周[一二三四五六日天末]")
    private val period = Regex("明晚|今晚|今早|明早|上午|中午|下午|晚上|早上|早晨|凌晨")
    private val timeToken = Regex("($number)\\s*(?:[:：](\\d+)|点(?:钟|整|半|一刻|三刻|($number)分|([0-9]{2})(?![0-9]))?)")
    private val prefix = Regex("^(?:嗯+|啊+|呃+|那个|这个|就是|我想要|我想|我准备|我打算|我要去|我要|请帮我|帮我|记得|提醒我)\\s*")

    override suspend fun parseTasks(text: String): List<TaskDraft> {
        val now = ZonedDateTime.now(clock)
        val parts = text.split(separators).map(String::trim).filter(String::isNotEmpty)
        val mixed = parts.any(contextOnly::containsMatchIn)
        val drafts = mutableListOf<TaskDraft>()
        for (part in parts) {
            if (contextOnly.containsMatchIn(part)) {
                if ("提醒我" in part) return emptyList()
                continue
            }
            // 与事实或偏好同说时，只保留边界清楚的指令。
            if (mixed && "提醒我" !in part) continue
            val dates = dateToken.findAll(part).toList()
            val times = timeToken.findAll(part).toList()
            val offsets = relative.findAll(part).toList()
            if (times.size > 1 || dates.size + offsets.size > 1) return emptyList()
            val date = dates.singleOrNull()?.value
            val time = times.singleOrNull()
            val offset = offsets.singleOrNull()
            val title = cleanTitle(part)
            if (title.isBlank()) return emptyList()
            drafts += draftFor(title, part, now, date, time, offset)
        }
        return drafts
    }

    private fun draftFor(
        title: String,
        text: String,
        now: ZonedDateTime,
        day: String?,
        time: MatchResult?,
        offset: MatchResult?
    ): TaskDraft {
        val invalid = TaskDraft(title, timeIssue = TaskTimeIssue.INVALID)
        val incomplete = TaskDraft(title, timeIssue = TaskTimeIssue.INCOMPLETE)
        val today = now.toLocalDate()
        var date = day?.let { resolveDay(it, today) }
        if (offset != null) {
            val count = parseNumber(offset.groupValues[1])?.takeIf { it > 0 }?.toLong() ?: return invalid
            val unit = offset.groupValues[2]
            if (unit != "天") {
                if (time != null || period.containsMatchIn(text)) return invalid
                val minutes = if (unit == "小时") count * 60 else count
                return TaskDraft(title, now.plusMinutes(minutes).toInstant().toEpochMilli())
            }
            date = today.plusDays(count)
        }
        val periods = period.findAll(text).toList()
        if (periods.size > 1) return invalid
        val partOfDay = periods.singleOrNull()?.value
        if (time == null) {
            return if (date != null || partOfDay != null || "提醒" in text) incomplete else TaskDraft(title)
        }

        val rawHour = parseNumber(time.groupValues[1])?.takeIf { it in 0..23 } ?: return invalid
        val minuteText = time.groupValues.drop(2).firstOrNull { it.isNotEmpty() }
        val minute = when {
            time.value.endsWith("半") -> 30
            time.value.endsWith("一刻") -> 15
            time.value.endsWith("三刻") -> 45
            minuteText == null -> 0
            else -> parseNumber(minuteText)?.takeIf { it in 0..59 } ?: return invalid
        }
        // “明晚十二点”可能指跨日零点，交给用户明确日期，不能当作中午。
        when (partOfDay) {
            "明晚", "今晚", "晚上" -> if (rawHour == 0 || rawHour == 12) return invalid
            "明早", "今早", "早上", "早晨", "上午", "凌晨" -> if (rawHour > 12) return invalid
        }
        val hour = when (partOfDay) {
            "下午", "晚上", "今晚", "明晚" -> if (rawHour in 1..11) rawHour + 12 else rawHour
            "中午" -> if (rawHour in 1..10) rawHour + 12 else rawHour
            "凌晨" -> if (rawHour == 12) 0 else rawHour
            else -> rawHour
        }
        if (date == null) return incomplete
        val local = date.atTime(LocalTime.of(hour, minute))
        if (now.zone.rules.getValidOffsets(local).size != 1) return invalid
        val ambiguous = partOfDay == null && rawHour in 1..11 && time.groupValues[2].isEmpty()
        return TaskDraft(
            title,
            local.atZone(now.zone).toInstant().toEpochMilli(),
            if (ambiguous) TaskTimeIssue.AMBIGUOUS else null
        )
    }

    private fun resolveDay(word: String, today: LocalDate): LocalDate = when (word) {
        "今天", "今日", "今晚", "今早" -> today
        "明天", "明早", "明晚" -> today.plusDays(1)
        "后天" -> today.plusDays(2)
        "大后天" -> today.plusDays(3)
        else -> {
            val day = when (word.last()) {
                '末' -> DayOfWeek.SATURDAY
                '天', '日' -> DayOfWeek.SUNDAY
                else -> DayOfWeek.of("一二三四五六".indexOf(word.last()) + 1)
            }
            when (word.first()) {
                '下' -> today.with(day).plusWeeks(1)
                '本', '这' -> today.with(day)
                else -> today.with(TemporalAdjusters.nextOrSame(day))
            }
        }
    }

    private fun cleanTitle(text: String): String {
        var title = text.replace(relative, "").replace(dateToken, "")
            .replace(period, "").replace(timeToken, "").trim()
        while (prefix.containsMatchIn(title)) title = title.replaceFirst(prefix, "")
        return title.trim()
    }

    private fun parseNumber(value: String): Int? {
        value.toIntOrNull()?.let { return it }
        val normalized = value.replace('两', '二').replace('〇', '零')
        fun digit(c: Char) = "零一二三四五六七八九".indexOf(c).takeIf { it >= 0 }
        if ('十' !in normalized) {
            return normalized.map { digit(it) ?: return null }.joinToString("").toIntOrNull()
        }
        val parts = normalized.split('十')
        if (parts.size != 2 || parts.any { it.length > 1 }) return null
        val tens = if (parts[0].isEmpty()) 1 else digit(parts[0].first()) ?: return null
        val units = if (parts[1].isEmpty()) 0 else digit(parts[1].first()) ?: return null
        return tens * 10 + units
    }
}
