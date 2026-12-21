package com.jimu.app.voice

import android.app.DatePickerDialog
import android.app.NotificationManager
import android.app.TimePickerDialog
import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.jimu.app.reminder.TaskReminderNotifier
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

private val dateFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd E", Locale.CHINA)
private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.CHINA)

private fun Long.localTime() = Instant.ofEpochMilli(this).atZone(ZoneId.systemDefault()).toLocalDateTime()

@Composable
internal fun TaskTextInput(state: VoiceInputState.TaskInput, actions: TaskInputActions, onRetry: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        state.message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        OutlinedTextField(
            value = state.transcript,
            onValueChange = actions.editTranscript,
            modifier = Modifier.fillMaxWidth(),
            label = { Text("待办原文") },
            placeholder = { Text("明晚八点提醒我做稳定性测试") },
            minLines = 2,
            maxLines = 5
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = actions.startManualDraft, modifier = Modifier.weight(1f)) {
                Text("手动填写")
            }
            Button(
                onClick = actions.parseTranscript,
                enabled = state.transcript.isNotBlank(),
                modifier = Modifier.weight(1f)
            ) { Text("整理待办") }
        }
        TextButton(onClick = onRetry, modifier = Modifier.fillMaxWidth()) { Text("改用语音") }
    }
}

@Composable
internal fun TaskReviewContent(
    review: VoiceInputState.TaskReview,
    actions: TaskInputActions,
    onRetry: () -> Unit,
    onDismiss: () -> Unit
) {
    val isRetry = review.saved.isNotEmpty()
    if (isRetry) {
        Text("已保存 ${review.saved.size} 条", fontWeight = FontWeight.SemiBold)
        SavedTaskList(review.saved)
        Text("以下待办尚未保存", fontWeight = FontWeight.SemiBold)
    } else {
        if (review.transcript.isNotBlank()) {
            Text("原文", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            Text(review.transcript, modifier = Modifier.padding(top = 4.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { actions.editTranscript(review.transcript) }) { Text("修改原文") }
            TextButton(onClick = onRetry) { Text("重新识别") }
        }
    }
    Text(
        "本次只创建待办，工作日志和作息偏好不会保存",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
    val now = System.currentTimeMillis()
    review.taskDrafts.forEachIndexed { index, draft ->
        Spacer(Modifier.height(12.dp))
        TaskDraftEditor(
            label = if (review.taskDrafts.size > 1) "待办 ${index + 1}" else "待办标题",
            draft = draft,
            problem = draft.validationError(now),
            onEdit = { actions.editDraft(index, it) }
        )
    }
    review.error?.let { Text(it, Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.error) }
    Spacer(Modifier.height(16.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f)) {
            Text(if (isRetry) "关闭" else "取消")
        }
        Button(
            onClick = { actions.confirmTasks(review.revision) },
            enabled = review.taskDrafts.isNotEmpty() && review.taskDrafts.all { it.validationError(now) == null },
            modifier = Modifier.weight(1f)
        ) { Text(if (isRetry) "仅重试未保存项" else "确认添加") }
    }
}

@Composable
private fun TaskDraftEditor(label: String, draft: TaskDraft, problem: String?, onEdit: (TaskDraft) -> Unit) {
    val due = draft.dueDateMillis?.localTime()
    var chooseDate by remember { mutableStateOf(false) }
    var timeForDate by remember { mutableStateOf<LocalDate?>(null) }
    fun setTime(value: LocalDateTime) {
        val zone = ZoneId.systemDefault()
        if (zone.rules.getValidOffsets(value).size != 1) {
            onEdit(draft.copy(dueDateMillis = null, timeIssue = TaskTimeIssue.INVALID))
        } else {
            onEdit(TaskDraft(draft.title, value.atZone(zone).toInstant().toEpochMilli()))
        }
    }
    Surface(
        shape = RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            OutlinedTextField(
                value = draft.title,
                onValueChange = { onEdit(draft.copy(title = it)) },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(label) },
                singleLine = true
            )
            if (problem != null && draft.title.isNotBlank()) {
                Text(problem, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            }
            if (due != null && draft.timeIssue == TaskTimeIssue.AMBIGUOUS) {
                Text(due.format(dateFormat), fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = { setTime(due) }) { Text("早上 ${due.format(timeFormat)}") }
                    val evening = due.plusHours(12)
                    OutlinedButton(onClick = { setTime(evening) }) { Text("晚上 ${evening.format(timeFormat)}") }
                }
            }
            if (due != null && draft.timeIssue == null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { chooseDate = true }) { Text(due.format(dateFormat)) }
                    TextButton(onClick = { timeForDate = due.toLocalDate() }) {
                        Text(due.format(timeFormat), style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (due == null || draft.timeIssue != null) {
                    TextButton(onClick = { chooseDate = true }) { Text("选择日期和时间") }
                } else {
                    Text("点击日期或时间可修改", style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.weight(1f))
                if (due != null || draft.timeIssue != null) {
                    TextButton(onClick = { onEdit(TaskDraft(draft.title)) }) { Text("不提醒") }
                } else {
                    Text("无提醒", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    val context = LocalContext.current
    if (chooseDate) {
        DisposableEffect(context) {
            val initial = due?.toLocalDate() ?: LocalDate.now()
            val picker = DatePickerDialog(context, { _, year, month, day ->
                val date = LocalDate.of(year, month + 1, day)
                if (due != null && draft.timeIssue == null) setTime(date.atTime(due.toLocalTime()))
                else timeForDate = date
            }, initial.year, initial.monthValue - 1, initial.dayOfMonth)
            picker.setOnDismissListener { chooseDate = false }
            picker.show()
            onDispose { picker.dismiss() }
        }
    }
    timeForDate?.let { date ->
        DisposableEffect(context, date) {
            val initial = due ?: LocalDateTime.now().plusHours(1)
            val picker = TimePickerDialog(context, { _, hour, minute ->
                setTime(date.atTime(hour, minute))
            }, initial.hour, initial.minute, true)
            picker.setOnDismissListener { timeForDate = null }
            picker.show()
            onDispose { picker.dismiss() }
        }
    }
}

@Composable
internal fun SavedTaskList(saved: List<TaskCreationResult.Saved>) {
    val context = LocalContext.current
    val canNotify = saved.none { it.reminder == ReminderStatus.REQUESTED } || notificationsEnabled(context)
    saved.forEach { result ->
        val task = result.task
        val warning = result.reminder == ReminderStatus.FAILED ||
            (result.reminder == ReminderStatus.REQUESTED && !canNotify)
        val message = when (result.reminder) {
            ReminderStatus.NONE -> "未设置提醒"
            ReminderStatus.REQUESTED -> if (canNotify) "提醒已交给系统，可能延迟" else "待办已保存，通知未开启"
            ReminderStatus.FAILED -> "待办已保存，提醒未安排"
        }
        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(task.title, style = MaterialTheme.typography.titleMedium)
            task.dueDate?.localTime()?.let {
                Text("${it.format(dateFormat)}  ${it.format(timeFormat)}")
            }
            Text(message, color = if (warning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary)
            if (warning) {
                Text(
                    if (result.reminder == ReminderStatus.FAILED) "可在待办编辑页重新设置时间"
                    else "请在系统设置中开启迹目的待办通知",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

private fun notificationsEnabled(context: Context): Boolean {
    val manager = context.getSystemService(NotificationManager::class.java)
    val channel = manager.getNotificationChannel(TaskReminderNotifier.CHANNEL_ID)
    return manager.areNotificationsEnabled() && channel != null && channel.importance != NotificationManager.IMPORTANCE_NONE
}
