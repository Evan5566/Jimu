package com.jimu.app.voice

import com.jimu.app.data.local.entity.TaskEntity
import com.jimu.app.reminder.TaskReminderController
import com.jimu.app.reminder.TaskReminderPlan
import kotlinx.coroutines.CancellationException

enum class ReminderStatus { NONE, REQUESTED, FAILED }

sealed interface TaskCreationResult {
    data class NotSaved(val reason: String) : TaskCreationResult
    data class Saved(val task: TaskEntity, val reminder: ReminderStatus) : TaskCreationResult
}

class VoiceTaskCreator(
    private val insert: suspend (String, Long?) -> TaskEntity?,
    private val reminders: TaskReminderController,
    private val nowMillis: () -> Long = System::currentTimeMillis
) {
    suspend fun create(draft: TaskDraft): TaskCreationResult {
        val problem = draft.validationError(nowMillis())
        if (problem != null) return TaskCreationResult.NotSaved(problem)

        val saved = try {
            insert(draft.title.trim(), draft.dueDateMillis)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } ?: return TaskCreationResult.NotSaved("待办未保存，请重试")

        // 写入已经成功。提醒失败时仍返回已保存的 ID，不能重新插入。
        val status = when {
            saved.dueDate == null -> ReminderStatus.NONE
            TaskReminderPlan.fromTask(saved, nowMillis()) == null -> ReminderStatus.FAILED
            else -> try {
                reminders.schedule(saved, mayRequestExactAlarmPermission = false)
                ReminderStatus.REQUESTED
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                ReminderStatus.FAILED
            }
        }
        return TaskCreationResult.Saved(saved, status)
    }
}
