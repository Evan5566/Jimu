package com.jimu.app.voice

import androidx.compose.runtime.collectAsState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.performTextReplacement
import androidx.lifecycle.viewmodel.compose.viewModel
import com.jimu.app.viewmodel.VoiceInputViewModel
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.jimu.app.data.local.entity.TaskEntity
import com.jimu.app.ui.theme.JimuTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class VoiceTaskSheetTest {
    @get:Rule val rule = createComposeRule()

    private var text: String? = null
    private var edited: TaskDraft? = null
    private var confirmed: Long? = null

    private fun show(state: VoiceInputState) {
        rule.setContent {
            JimuTheme {
                VoiceInputSheet(
                    target = VoiceInputTarget.TASK,
                    state = state,
                    onDismiss = {},
                    onStartRecording = { error("文字路径不应申请麦克风") },
                    onStopRecording = {},
                    onCancelRecording = {},
                    onRetry = {},
                    taskActions = TaskInputActions(
                        editTranscript = { text = it },
                        parseTranscript = {},
                        startManualDraft = {},
                        editDraft = { _, draft -> edited = draft },
                        confirmTasks = { confirmed = it }
                    ),
                    onConfirmAddHabit = { _, _ -> },
                    onConfirmAddGoal = {}
                )
            }
        }
    }

    @Test fun mixedInputCanBeCorrectedBeforeConfirmingOnlyOneTask() {
        val writes = mutableListOf<TaskDraft>()
        rule.setContent {
            val context = LocalContext.current.applicationContext
            val vm = viewModel<VoiceInputViewModel> {
                VoiceInputViewModel(
                    createTask = { draft ->
                        writes += draft
                        TaskCreationResult.Saved(
                            TaskEntity(id = 42, title = draft.title, dueDate = draft.dueDateMillis),
                            ReminderStatus.REQUESTED
                        )
                    },
                    createHabit = { _, _ -> error("不应创建习惯") },
                    createGoal = { error("不应创建目标") },
                    speechToTextRepository = AndroidSpeechToTextRepository(context),
                    taskParseRepository = MockTaskParseRepository()
                )
            }
            JimuTheme {
                VoiceInputSheet(
                    target = VoiceInputTarget.TASK,
                    state = vm.state.collectAsState().value,
                    onDismiss = vm::reset,
                    onStartRecording = { error("不应开始录音") },
                    onStopRecording = vm::stopListening,
                    onCancelRecording = vm::cancelListening,
                    onRetry = {},
                    taskActions = TaskInputActions(
                        vm::editTranscript, vm::parseTranscript, vm::startManualDraft,
                        vm::editDraft, vm::confirmTasks
                    ),
                    onConfirmAddHabit = { _, _ -> },
                    onConfirmAddGoal = {}
                )
            }
        }
        fun click(label: String) = rule.onNodeWithText(label).performScrollTo().performClick()
        val sentence = "昨晚解决了串口丢包。明晚八点提醒我做稳定性测试。这周尽量十一点前睡。"
        click("输入文字")
        rule.onNode(hasSetTextAction()).performTextReplacement(sentence)
        click("整理待办")
        rule.onNodeWithText("20:00").assertExists()
        click("修改原文")
        rule.onNode(hasSetTextAction()).performTextReplacement(sentence.replace("八点", "九点"))
        click("整理待办")
        rule.onNodeWithText("21:00").assertExists()
        rule.runOnIdle { assertEquals(0, writes.size) }
        click("确认添加")
        rule.onNodeWithText("已保存 1 条待办").assertExists()
        val expected = LocalDate.now().plusDays(1).atTime(21, 0).atZone(ZoneId.systemDefault())
        rule.runOnIdle {
            assertEquals(TaskDraft("做稳定性测试", expected.toInstant().toEpochMilli()), writes.single())
        }
    }

    @Test fun canTypeWithoutMicrophone() {
        show(VoiceInputState.Idle)
        rule.onNodeWithText("输入文字").assertIsEnabled().performClick()
        rule.runOnIdle { assertEquals("", text) }
    }

    @Test fun unresolvedTimeBlocksConfirm() {
        val tomorrow = LocalDate.now().plusDays(1)
        fun at(hour: Int) = tomorrow.atTime(hour, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val draft = TaskDraft("开会", at(8), TaskTimeIssue.AMBIGUOUS)
        show(VoiceInputState.TaskReview("明天八点开会", listOf(draft), 17))
        rule.onNodeWithText("确认添加").assertIsNotEnabled()
        rule.onNodeWithText("晚上 20:00").performScrollTo().performClick()
        rule.runOnIdle {
            assertEquals(TaskDraft("开会", at(20)), edited)
            assertNull(confirmed)
        }
    }

    @Test fun savingBlocksRepeatClick() {
        show(VoiceInputState.TaskSaving)
        rule.onNodeWithText("正在保存").assertIsDisplayed()
        rule.onNodeWithText("确认添加").assertDoesNotExist()
    }

    @Test fun savedButAlarmFailedShowsWarning() {
        val saved = TaskCreationResult.Saved(TaskEntity(42, "做测试"), ReminderStatus.FAILED)
        show(VoiceInputState.TaskResult(listOf(saved)))
        rule.onNodeWithText("待办已保存，提醒未安排").assertIsDisplayed()
        rule.onNodeWithText("确认添加").assertDoesNotExist()
    }

    @Test fun confirmsOnlyDisplayedRevision() {
        show(VoiceInputState.TaskReview("整理资料", listOf(TaskDraft("整理资料")), 12))
        rule.onNodeWithText("确认添加").performScrollTo().performClick()
        rule.runOnIdle { assertEquals(12L, confirmed) }
    }

    @Test fun speechFailureKeepsManualOption() {
        show(VoiceInputState.TaskInput("开会", "语音识别需要联网"))
        rule.onNodeWithText("开会").assertIsDisplayed()
        rule.onNodeWithText("手动填写").assertIsEnabled()
    }
}
