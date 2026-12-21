package com.jimu.app.voice

import com.jimu.app.data.local.entity.TaskEntity
import com.jimu.app.reminder.TaskReminderController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceTaskCreatorTest {
    private val events = mutableListOf<String>()
    private var now = 1000L
    private var failSchedule = false
    private val draft = TaskDraft("  测试  ", 2000L)
    private val saved = TaskEntity(id = 42, title = "测试", dueDate = 2000L)
    private val reminders = object : TaskReminderController {
        override fun cancel(taskId: Long) = error("新增不应取消已有提醒")

        override fun schedule(task: TaskEntity, mayRequestExactAlarmPermission: Boolean) {
            events += "schedule:${task.id}"
            assertEquals(saved, task)
            if (failSchedule) error("系统拒绝调度")
        }
    }

    private fun creator(insert: suspend (String, Long?) -> TaskEntity? = { title, due ->
        events += "insert"
        saved.copy(title = title, dueDate = due)
    }) = VoiceTaskCreator(insert, reminders) { now }

    @Test
    fun schedulesOnlyAfterInsert() = runTest {
        val result = creator().create(draft)
        assertEquals(listOf("insert", "schedule:42"), events)
        assertEquals(TaskCreationResult.Saved(saved, ReminderStatus.REQUESTED), result)
    }

    @Test
    fun invalidDraftNeverInserts() = runTest {
        listOf(draft.copy(title = "  "), draft.copy(dueDateMillis = now),
            draft.copy(dueDateMillis = now - 1), draft.copy(timeIssue = TaskTimeIssue.AMBIGUOUS),
            draft.copy(timeIssue = TaskTimeIssue.INVALID)).forEach {
            assertTrue(creator().create(it) is TaskCreationResult.NotSaved)
        }
        assertTrue(events.isEmpty())
    }

    @Test
    fun insertFailureNeverSchedules() = runTest {
        assertTrue(creator { _, _ -> null }.create(draft) is TaskCreationResult.NotSaved)
        assertTrue(creator { _, _ -> error("写入失败") }.create(draft) is TaskCreationResult.NotSaved)
        assertTrue(events.isEmpty())
    }

    @Test
    fun alarmFailureStillReturnsSaved() = runTest {
        failSchedule = true
        assertEquals(TaskCreationResult.Saved(saved, ReminderStatus.FAILED), creator().create(draft))
        assertEquals(listOf("insert", "schedule:42"), events)
    }

    @Test
    fun timePassedDuringInsertAndUnusableIdDoNotClaimScheduled() = runTest {
        val invalid = saved.copy(id = Int.MAX_VALUE.toLong() + 1)
        assertEquals(TaskCreationResult.Saved(invalid, ReminderStatus.FAILED), creator { _, _ -> invalid }.create(draft))
        val result = creator { _, _ -> now = 2000L; saved }.create(draft)
        assertEquals(TaskCreationResult.Saved(saved, ReminderStatus.FAILED), result)
        assertTrue(events.isEmpty())
    }

    @Test
    fun noTimeSkipsAlarm() = runTest {
        val result = creator().create(draft.copy(dueDateMillis = null))
        assertEquals(TaskCreationResult.Saved(saved.copy(dueDate = null), ReminderStatus.NONE), result)
        assertEquals(listOf("insert"), events)
    }

    @Test
    fun cancellationIsNotReportedAsInsertFailure() {
        assertThrows(CancellationException::class.java) {
            runTest { creator { _, _ -> throw CancellationException() }.create(draft) }
        }
    }
}
