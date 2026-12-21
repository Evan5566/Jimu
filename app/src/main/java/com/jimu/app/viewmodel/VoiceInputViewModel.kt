package com.jimu.app.viewmodel

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.jimu.app.data.repository.GoalRepository
import com.jimu.app.data.repository.HabitRepository
import com.jimu.app.data.repository.TaskRepository
import com.jimu.app.reminder.TaskReminderController
import com.jimu.app.voice.TaskCreationResult
import com.jimu.app.voice.VoiceTaskCreator
import com.jimu.app.voice.validationError
import com.jimu.app.voice.GoalDraft
import com.jimu.app.voice.HabitDraft
import com.jimu.app.voice.SpeechToTextRepository
import com.jimu.app.voice.TaskDraft
import com.jimu.app.voice.TaskParseRepository
import com.jimu.app.voice.VoiceInputState
import com.jimu.app.voice.VoiceInputTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class VoiceInputViewModel(
    private val createTask: suspend (TaskDraft) -> TaskCreationResult,
    private val createHabit: suspend (String, String) -> Unit,
    private val createGoal: suspend (String) -> Unit,
    private val speechToTextRepository: SpeechToTextRepository,
    private val taskParseRepository: TaskParseRepository,
    private val nowMillis: () -> Long = System::currentTimeMillis
) : ViewModel() {
    private val _state = MutableStateFlow<VoiceInputState>(VoiceInputState.Idle)
    val state: StateFlow<VoiceInputState> = _state.asStateFlow()

    // 单调递增，关闭面板也不归零。旧按钮和旧识别器不能操作新一轮草稿。
    private var revision = 0L
    private var pendingJob: Job? = null
    private var speechFailure: ((String) -> Unit)? = null
    private var lastText = ""

    private fun canReplaceInput(): Boolean = when (val current = state.value) {
        VoiceInputState.TaskSaving, is VoiceInputState.TaskResult -> false
        is VoiceInputState.TaskReview -> current.saved.isEmpty()
        else -> true
    }

    private fun invalidate() {
        revision++
        pendingJob?.cancel()
        pendingJob = null
        speechFailure = null
    }

    fun startListening(target: VoiceInputTarget) {
        if (!canReplaceInput()) return
        invalidate()
        val token = revision
        var partial = ""
        _state.value = VoiceInputState.Recording()
        fun fail(message: String) {
            if (token != revision) return
            invalidate()
            if (target == VoiceInputTarget.TASK && partial.isNotBlank()) lastText = partial
            setError(message, target)
        }
        speechFailure = ::fail
        try {
            speechToTextRepository.startListening(
                onPartialResult = { text ->
                    if (token == revision) {
                        partial = text
                        if (state.value is VoiceInputState.Recording) {
                            _state.value = VoiceInputState.Recording(text)
                        }
                    }
                },
                onFinalResult = { final ->
                    if (token == revision) {
                        invalidate()
                        handleFinalTranscript(target, final.ifBlank { partial }.trim())
                    }
                },
                onError = ::fail
            )
        } catch (_: RuntimeException) {
            fail("系统语音识别暂不可用")
        }
    }

    fun stopListening() {
        if (state.value !is VoiceInputState.Recording) return
        _state.value = VoiceInputState.Processing
        val fail = speechFailure ?: return
        pendingJob = viewModelScope.launch {
            delay(10_000)
            fail("语音识别超时，请检查文字或重新识别")
            speechToTextRepository.cancel()
        }
        try {
            speechToTextRepository.stopListening()
        } catch (_: RuntimeException) {
            fail("系统语音识别中断，请重试")
        }
    }

    fun cancelListening() {
        if (state.value !is VoiceInputState.Recording) return
        invalidate()
        speechToTextRepository.cancel()
        _state.value = if (lastText.isEmpty()) VoiceInputState.Idle else VoiceInputState.TaskInput(lastText)
    }

    fun reset() {
        if (state.value == VoiceInputState.TaskSaving) return
        invalidate()
        lastText = ""
        speechToTextRepository.cancel()
        _state.value = VoiceInputState.Idle
    }

    fun setError(message: String, target: VoiceInputTarget) {
        if (!canReplaceInput()) return
        _state.value = if (target == VoiceInputTarget.TASK) {
            VoiceInputState.TaskInput(lastText, message)
        } else VoiceInputState.Error(message)
    }

    fun editTranscript(text: String) {
        if (!canReplaceInput()) return
        invalidate()
        lastText = text
        _state.value = VoiceInputState.TaskInput(text)
    }

    fun parseTranscript() {
        val input = state.value as? VoiceInputState.TaskInput ?: return
        val text = input.transcript.trim()
        if (text.isBlank()) return
        invalidate()
        val token = revision
        _state.value = VoiceInputState.Processing
        pendingJob = viewModelScope.launch {
            val drafts = try {
                taskParseRepository.parseTasks(text)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            if (token != revision) return@launch
            _state.value = if (drafts.isEmpty()) {
                input.copy(message = "没能确定待办内容，请修改原文或手动填写")
            } else {
                VoiceInputState.TaskReview(input.transcript, drafts, token)
            }
        }
    }

    fun startManualDraft() {
        if (!canReplaceInput()) return
        invalidate()
        _state.value = VoiceInputState.TaskReview(lastText, listOf(TaskDraft("")), revision)
    }

    fun editDraft(index: Int, draft: TaskDraft) {
        val review = state.value as? VoiceInputState.TaskReview ?: return
        if (index !in review.taskDrafts.indices) return
        val edited = review.taskDrafts.toMutableList().apply { this[index] = draft }
        _state.value = review.copy(taskDrafts = edited, revision = ++revision, error = null)
    }

    fun confirmTasks(revision: Long) {
        val review = state.value as? VoiceInputState.TaskReview ?: return
        if (review.revision != revision || review.taskDrafts.isEmpty()) return
        val now = nowMillis()
        val problem = review.taskDrafts.firstNotNullOfOrNull { it.validationError(now) }
        if (problem != null) {
            _state.value = review.copy(error = problem)
            return
        }
        // 在启动协程前锁定本次确认，连点与重组不能进入第二次写入。
        _state.value = VoiceInputState.TaskSaving
        viewModelScope.launch {
            val saved = review.saved.toMutableList()
            val pending = mutableListOf<TaskDraft>()
            var failure: String? = null
            for (draft in review.taskDrafts) {
                when (val result = createTask(draft)) {
                    is TaskCreationResult.Saved -> saved += result
                    is TaskCreationResult.NotSaved -> {
                        pending += draft
                        failure = result.reason
                    }
                }
            }
            _state.value = if (pending.isEmpty()) {
                VoiceInputState.TaskResult(saved)
            } else {
                review.copy(
                    taskDrafts = pending,
                    revision = ++this@VoiceInputViewModel.revision,
                    saved = saved,
                    error = failure
                )
            }
        }
    }

    fun addHabit(
        title: String,
        description: String,
        onDone: () -> Unit = {}
    ) {
        val finalTitle = title.trim()
        if (finalTitle.isBlank()) return

        viewModelScope.launch {
            createHabit(finalTitle, description)
            _state.value = VoiceInputState.Idle
            onDone()
        }
    }

    fun addGoal(
        title: String,
        onDone: () -> Unit = {}
    ) {
        val finalTitle = title.trim()
        if (finalTitle.isBlank()) return

        viewModelScope.launch {
            createGoal(finalTitle)
            _state.value = VoiceInputState.Idle
            onDone()
        }
    }

    private fun handleFinalTranscript(target: VoiceInputTarget, text: String) {
        if (text.isBlank()) {
            setError("没有识别到有效内容", target)
            return
        }
        when (target) {
            VoiceInputTarget.TASK -> {
                editTranscript(text)
                parseTranscript()
            }
            VoiceInputTarget.HABIT -> {
                val title = extractHabitTitle(text)
                _state.value = if (title.isBlank()) VoiceInputState.Error("没有提取到有效的习惯名称")
                else VoiceInputState.HabitReview(text, HabitDraft(title))
            }
            VoiceInputTarget.GOAL -> {
                val title = extractGoalTitle(text)
                _state.value = if (title.isBlank()) VoiceInputState.Error("没有提取到有效的目标名称")
                else VoiceInputState.GoalReview(text, GoalDraft(title))
            }
        }
    }

    override fun onCleared() {
        invalidate()
        super.onCleared()
        speechToTextRepository.release()
    }

    private fun extractHabitTitle(raw: String): String {
        val normalized = raw.trim()

        val cleaned = normalized
            .replace(Regex("^(嗯+|啊+|呃+|那个|这个|就是)+"), "")
            .replace(Regex("^(我想|我想要|我准备|我打算|我要|我要开始|我要养成|帮我|请帮我)+"), "")
            .replace(Regex("(帮我)?(新增|添加|创建|加一个)(一条|一个)?习惯"), "")
            .replace(Regex("(开始|养成|建立|保持)(一个)?习惯"), "")
            .replace(Regex("^(以后|之后|从今天开始|从现在开始)+"), "")
            .replace(Regex("^(每天|每日)+"), "")
            .replace(Regex("^(习惯是|习惯叫做)+"), "")
            .replace(Regex("^(我要坚持|我想坚持)+"), "")
            .replace(Regex("[，。,.；;！!？?]+"), "")
            .replace(Regex("\\s+"), "")
            .trim()

        return cleaned.takeIf { it.isNotBlank() } ?: ""
    }

    private fun extractGoalTitle(raw: String): String {
        val normalized = raw.trim()

        val cleaned = normalized
            .replace(Regex("^(嗯+|啊+|呃+|那个|就是)+"), "")
            .replace(Regex("^(我想|我想要|我准备|我打算|我要|帮我|请帮我)+"), "")
            .replace(Regex("(帮我)?(新增|添加|创建|设定|新建|加一个)(一条|一个)?目标"), "")
            .replace(Regex("(设定|建立|创建)(一条|一个)?目标"), "")
            .replace(Regex("^(目标是|我的目标是|我今年的目标是|我最近的目标是)+"), "")
            .replace(Regex("^(以后|之后|从今天开始|从现在开始)+"), "")
            .replace(Regex("[，。,.；;！!？?]+"), "")
            .replace(Regex("\\s+"), "")
            .trim()
            .let(::normalizeGoalPeriodWords)

        return cleaned.takeIf { it.isNotBlank() } ?: ""
    }

    private fun normalizeGoalPeriodWords(text: String): String {
        return text
            .replace(Regex("^这个月"), "本月")
            .replace(Regex("^当月"), "本月")
            .replace(Regex("^这一个月"), "本月")
            .replace(Regex("^这月"), "本月")
            .replace(Regex("^这个星期"), "本周")
            .replace(Regex("^这星期"), "本周")
            .replace(Regex("^这一周"), "本周")
            .replace(Regex("^这周"), "本周")
            .replace(Regex("^当周"), "本周")
            .replace(Regex("^今年"), "本年")
            .replace(Regex("^这一年"), "本年")
            .replace(Regex("^当年"), "本年")
            .replace(Regex("^今天"), "今日")
    }
}

class VoiceInputViewModelFactory(
    private val taskRepository: TaskRepository,
    private val reminders: TaskReminderController,
    private val habitRepository: HabitRepository,
    private val goalRepository: GoalRepository,
    private val speechToTextRepository: SpeechToTextRepository,
    private val taskParseRepository: TaskParseRepository
) : ViewModelProvider.Factory {

    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        if (modelClass.isAssignableFrom(VoiceInputViewModel::class.java)) {
            @Suppress("UNCHECKED_CAST")
            return VoiceInputViewModel(
                createTask = VoiceTaskCreator(taskRepository::addTask, reminders)::create,
                createHabit = habitRepository::addHabit,
                createGoal = goalRepository::addGoal,
                speechToTextRepository = speechToTextRepository,
                taskParseRepository = taskParseRepository
            ) as T
        }
        throw IllegalArgumentException("Unknown ViewModel class")
    }
}
