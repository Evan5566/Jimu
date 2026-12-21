package com.jimu.app.voice

enum class TaskTimeIssue { AMBIGUOUS, INCOMPLETE, INVALID }

data class TaskDraft(
    val title: String,
    val dueDateMillis: Long? = null,
    val timeIssue: TaskTimeIssue? = null
)

fun TaskDraft.validationError(nowMillis: Long): String? = when {
    title.isBlank() -> "请填写待办标题"
    timeIssue == TaskTimeIssue.AMBIGUOUS -> "是早上还是晚上？"
    timeIssue == TaskTimeIssue.INVALID -> "时间无效，请重新选择"
    timeIssue == TaskTimeIssue.INCOMPLETE -> "请补充日期和时间，或选择不提醒"
    dueDateMillis != null && dueDateMillis <= nowMillis -> "时间已过，请重新选择或取消提醒"
    else -> null
}
