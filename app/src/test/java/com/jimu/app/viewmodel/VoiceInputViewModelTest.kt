package com.jimu.app.viewmodel

import com.jimu.app.data.local.entity.TaskEntity
import com.jimu.app.reminder.TaskReminderController
import com.jimu.app.voice.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceInputViewModelTest {
    private val dispatcher = StandardTestDispatcher()
    private val now = Instant.parse("2026-12-20T16:00:00Z")
    private val parser = MockTaskParseRepository(Clock.fixed(now, ZoneId.of("Asia/Shanghai")))
    private val speech = TestSpeech()
    private val inserted = mutableListOf<TaskEntity>()
    private val scheduledIds = mutableListOf<Long>()
    private var failTitle: String? = null
    private var failAlarm = false
    private val creator = VoiceTaskCreator(
        insert = { title, due ->
            if (title == failTitle) error("写入异常")
            TaskEntity(id = inserted.size + 1L, title = title, dueDate = due).also(inserted::add)
        },
        reminders = object : TaskReminderController {
            override fun cancel(taskId: Long) = error("不应取消")
            override fun schedule(task: TaskEntity, mayRequestExactAlarmPermission: Boolean) {
                if (failAlarm) error("调度失败")
                scheduledIds += task.id
            }
        },
        nowMillis = now::toEpochMilli
    )

    private fun model(parse: suspend (String) -> List<TaskDraft> = parser::parseTasks) =
        VoiceInputViewModel(
            createTask = creator::create,
            createHabit = { _, _ -> error("不应写入习惯") },
            createGoal = { error("不应写入目标") },
            speechToTextRepository = speech,
            taskParseRepository = object : TaskParseRepository {
                override suspend fun parseTasks(text: String) = parse(text)
            },
            nowMillis = now::toEpochMilli
        )

    private fun VoiceInputViewModel.review() = state.value as VoiceInputState.TaskReview
    private fun VoiceInputViewModel.input() = state.value as VoiceInputState.TaskInput

    @Before fun setup() = Dispatchers.setMain(dispatcher)
    @After fun tearDown() = Dispatchers.resetMain()

    @Test
    fun typedCorrectionInvalidatesOldDraft() = runTest {
        val vm = model()
        vm.startListening(VoiceInputTarget.TASK)
        speech.final("明晚八点做测试")
        advanceUntilIdle()
        val old = vm.review()
        vm.editTranscript("明晚九点做测试")
        vm.confirmTasks(old.revision)
        vm.parseTranscript()
        advanceUntilIdle()
        vm.confirmTasks(old.revision)
        advanceUntilIdle()
        assertTrue(inserted.isEmpty())
        vm.confirmTasks(vm.review().revision)
        advanceUntilIdle()
        assertEquals(Instant.parse("2026-12-22T13:00:00Z").toEpochMilli(), inserted.single().dueDate)
        assertEquals(listOf(1L), scheduledIds)
    }

    @Test
    fun cancelDropsLateResponse() = runTest {
        val vm = model { delay(1000); listOf(TaskDraft(it)) }
        vm.startListening(VoiceInputTarget.TASK)
        val lateFinal = speech.final
        speech.final("旧草稿")
        runCurrent()
        vm.reset()
        vm.editTranscript("新文字")
        lateFinal("重发")
        advanceUntilIdle()
        assertEquals("新文字", vm.input().transcript)
        assertTrue(inserted.isEmpty())
    }

    @Test
    fun duplicateConfirmWritesOnce() = runTest {
        val vm = model()
        vm.startListening(VoiceInputTarget.TASK)
        speech.final("明晚八点做测试")
        speech.final("重复识别")
        speech.error("迟到的错误")
        advanceUntilIdle()
        val old = vm.review()
        val nine = Instant.parse("2026-12-22T13:00:00Z").toEpochMilli()
        vm.editDraft(0, old.taskDrafts.single().copy(dueDateMillis = nine))
        vm.confirmTasks(old.revision)
        val current = vm.review()
        vm.confirmTasks(current.revision)
        vm.confirmTasks(current.revision)
        vm.reset()
        assertTrue(vm.state.value is VoiceInputState.TaskSaving)
        advanceUntilIdle()
        vm.confirmTasks(current.revision)
        advanceUntilIdle()
        assertEquals("做测试", inserted.single().title)
        assertEquals(nine, inserted.single().dueDate)
        assertEquals(listOf(1L), scheduledIds)
        assertTrue(vm.state.value is VoiceInputState.TaskResult)
    }

    @Test
    fun retrySkipsSavedRows() = runTest {
        val vm = model()
        vm.editTranscript("明晚八点开会，明晚九点交报告")
        vm.parseTranscript()
        advanceUntilIdle()
        failTitle = "交报告"
        failAlarm = true
        val first = vm.review().revision
        vm.confirmTasks(first)
        advanceUntilIdle()
        assertEquals(ReminderStatus.FAILED, vm.review().saved.single().reminder)
        assertEquals("交报告", vm.review().taskDrafts.single().title)
        vm.editTranscript("明晚八点开会，明晚九点交报告")
        vm.confirmTasks(first)
        failAlarm = false
        failTitle = null
        vm.confirmTasks(vm.review().revision)
        advanceUntilIdle()
        assertEquals(listOf("开会", "交报告"), inserted.map { it.title })
        assertEquals(listOf(2L), scheduledIds)
        assertEquals(2, (vm.state.value as VoiceInputState.TaskResult).saved.size)
    }

    @Test
    fun parseFailureRetainsInput() = runTest {
        for (vm in listOf(model { error("解析失败") }, model { emptyList() })) {
            vm.editTranscript("拒绝丢失的文字")
            vm.parseTranscript()
            advanceUntilIdle()
            assertEquals("拒绝丢失的文字", vm.input().transcript)
            assertNotNull(vm.input().message)
            vm.startManualDraft()
            val manual = vm.review()
            assertEquals("拒绝丢失的文字", manual.transcript)
            vm.confirmTasks(manual.revision)
            advanceUntilIdle()
            assertTrue(inserted.isEmpty())
        }
    }

    @Test
    fun offlineSpeechKeepsPartialTextAndAllowsManualEntry() = runTest {
        val vm = model()
        vm.startListening(VoiceInputTarget.TASK)
        speech.partial("测试")
        vm.stopListening()
        speech.error("断网")
        assertEquals("测试", vm.input().transcript)
        vm.startManualDraft()
        vm.editDraft(0, TaskDraft("离线录入"))
        vm.confirmTasks(vm.review().revision)
        advanceUntilIdle()
        assertEquals("离线录入", inserted.single().title)
        assertTrue(scheduledIds.isEmpty())
    }

    @Test
    fun unresolvedTimeBlocksWholeBatchAndCancelDoesNotWrite() = runTest {
        val vm = model()
        vm.editTranscript("买菜，明天八点打球")
        vm.parseTranscript()
        advanceUntilIdle()
        val review = vm.review()
        vm.confirmTasks(review.revision)
        advanceUntilIdle()
        assertTrue(inserted.isEmpty())
        vm.editDraft(1, TaskDraft("打球"))
        val valid = vm.review()
        vm.reset()
        vm.confirmTasks(valid.revision)
        advanceUntilIdle()
        assertTrue(inserted.isEmpty())
        assertTrue(scheduledIds.isEmpty())
    }

    @Test
    fun failedStopAndMissingCallbackAllowTypingWithoutLosingPartial() = runTest {
        val vm = model()
        for (throws in listOf(true, false)) {
            speech.failStop = throws
            vm.startListening(VoiceInputTarget.TASK)
            speech.partial("保留测试标题")
            vm.stopListening()
            advanceTimeBy(15_000)
            speech.final("过期文本")
            assertEquals("保留测试标题", vm.input().transcript)
            assertNotNull(vm.input().message)
        }
        assertTrue(inserted.isEmpty())
    }

    @Test
    fun staleSpeechCannotChangeHabitOrGoal() = runTest {
        val vm = model()
        vm.startListening(VoiceInputTarget.TASK)
        val first = speech.final
        vm.reset()
        vm.startListening(VoiceInputTarget.HABIT)
        first("待办文本")
        speech.final("每天喝水")
        advanceUntilIdle()
        assertTrue(vm.state.value is VoiceInputState.HabitReview)
        vm.reset()
        vm.startListening(VoiceInputTarget.GOAL)
        speech.final("今年读书")
        advanceUntilIdle()
        assertTrue(vm.state.value is VoiceInputState.GoalReview)
        assertTrue(inserted.isEmpty())
    }
}

private class TestSpeech : SpeechToTextRepository {
    lateinit var final: (String) -> Unit
    lateinit var partial: (String) -> Unit
    lateinit var error: (String) -> Unit
    override fun startListening(
        onReady: () -> Unit,
        onPartialResult: (String) -> Unit,
        onFinalResult: (String) -> Unit,
        onError: (String) -> Unit
    ) {
        partial = onPartialResult
        final = onFinalResult
        error = onError
        onReady()
    }
    var failStop = false
    override fun stopListening() {
        if (failStop) error("系统识别不可用")
    }
    override fun cancel() = Unit
    override fun release() = Unit
}
