package com.jimu.app.voice

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class MockTaskParseRepositoryTest {
    private val zone = ZoneId.of("Asia/Shanghai")
    private val parser = MockTaskParseRepository(Clock.fixed(Instant.parse("2026-12-31T15:50:00Z"), zone))

    private fun due(hour: Int, minute: Int = 0) =
        LocalDateTime.of(2027, 1, 1, hour, minute).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun tomorrowEveningUsesLocalDate() = runTest {
        for (time in listOf("明晚八点", "明天晚上八点", "明晚8:00", "明晚八点整", "明天20:00")) {
            assertEquals(time, TaskDraft("做稳定性测试", due(20)),
                parser.parseTasks("${time}提醒我做稳定性测试").single())
        }
        for (time in listOf("明晚八点半", "明晚8：30", "明晚8点30分")) {
            assertEquals(time, TaskDraft("开会", due(20, 30)), parser.parseTasks("${time}开会").single())
        }
    }

    @Test
    fun ambiguousOrInvalidTimeNeedsChoice() = runTest {
        assertEquals(TaskDraft("开会", due(8), TaskTimeIssue.AMBIGUOUS),
            parser.parseTasks("明天八点开会").single())
        for (time in listOf("25:75", "8:60", "二十五点", "8点90分")) {
            assertEquals(time, TaskDraft("开会", null, TaskTimeIssue.INVALID),
                parser.parseTasks("明天${time}开会").single())
        }
        for (text in listOf("晚上八点开会", "明天提醒我开会", "提醒我开会", "明天开会")) {
            assertEquals(text, TaskTimeIssue.INCOMPLETE, parser.parseTasks(text).single().timeIssue)
        }
        assertEquals(TaskDraft("整理会议纪要"), parser.parseTasks("整理会议纪要").single())
    }

    @Test
    fun mixedSpeechKeepsOnlyAction() = runTest {
        val text = "昨晚解决了串口丢包。明晚八点提醒我做稳定性测试。这周尽量十一点前睡。"
        assertEquals(listOf(TaskDraft("做稳定性测试", due(20))), parser.parseTasks(text))
        assertTrue(parser.parseTasks("昨晚解决了串口丢包。这周尽量十一点前睡。").isEmpty())
        assertTrue(parser.parseTasks(text.replace("。", "")).isEmpty())
    }

    @Test
    fun twoExplicitTasksStaySeparate() = runTest {
        assertEquals(listOf(TaskDraft("开会", due(8)), TaskDraft("交报告", due(21))),
            parser.parseTasks("明早八点开会，明晚九点交报告。"))
        assertEquals(listOf("买菜", "取快递"), parser.parseTasks("买菜，然后取快递").map { it.title })
    }

    @Test
    fun doesNotTreatWordsAfterHourAsMinutes() = runTest {
        assertEquals(TaskDraft("一起开会", due(20)), parser.parseTasks("明晚八点一起开会").single())
        assertEquals(TaskDraft("请假", due(8)), parser.parseTasks("明早八点提醒我请假").single())
        assertEquals(TaskDraft("交报告", due(20, 15)), parser.parseTasks("明晚八点一刻交报告").single())
    }

    @Test
    fun midnightIsNotNoonAndConflictingPeriodsAreNotGuessed() = runTest {
        for (time in listOf("明晚十二点", "明早20:15", "明晚上午八点")) {
            assertEquals(time, TaskTimeIssue.INVALID, parser.parseTasks("${time}开会").single().timeIssue)
        }
        assertEquals(TaskDraft("开会", due(12)), parser.parseTasks("明天中午十二点开会").single())
    }

    @Test
    fun relativeTimeKeepsRequestedMinuteAndExplicitDay() = runTest {
        assertEquals(TaskDraft("关电源", due(0, 10)), parser.parseTasks("20分钟后提醒我关电源").single())
        assertEquals(TaskDraft("开会", due(0, 50)), parser.parseTasks("一小时后开会").single())
        assertEquals(TaskDraft("开会", due(15)), parser.parseTasks("一天后下午三点开会").single())
        assertTrue(parser.parseTasks("明晚八点提醒我").isEmpty())
    }
}
