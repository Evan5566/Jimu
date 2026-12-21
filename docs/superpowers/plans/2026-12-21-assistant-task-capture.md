# 迹目第一阶段 · 从一句话到一条可靠的待办 Implementation Plan

> **执行方式** 依项目指南，由 Codex 在本窗口使用 `superpowers:executing-plans` 逐项实施和自查。用勾选框跟踪进度。

**Goal:** 在首页说出或输入“明晚八点提醒我做稳定性测试”，把草稿改到明晚 21:00，确认后只新增一条待办，并立即交给手机系统安排提醒。

**Architecture:** 复用首页语音面板。语音和打字共用一份可编辑草稿，本地规则或测试中的模拟响应只负责提出建议。由 ViewModel 检查当前草稿和确认状态，保存成功后用数据库返回的待办 ID 安排提醒。

**Tech Stack:** Kotlin、Compose Material 3、ViewModel、StateFlow、Room 2.6.1（数据库版本 5）、Android SpeechRecognizer 与 AlarmManager、JUnit 4、kotlinx-coroutines-test。

**依据** 本轮按工作区的第一阶段产品路线和项目指南实施。功能范围和验收标准见下文，验证记录见[开发日志](../../../DEV_LOG.md)。

## 本窗口交付什么

**本窗口的本地开发和模拟器验收已完成，真实手机待验。** 基线为 `main` 的 `0cfcf28` 加当前工作区。由 Codex 在本窗口自行开发、自查和验证。第一阶段覆盖 A1–A4，本次只交付 A1 的录入与纠错、A2 的确认创建，以及已有到期提醒的接通。

| 使用时刻 | 手机上应当发生的事 |
| --- | --- |
| 想起一件事 | 首页右下角 → 待办。可直接说话或打字。录音权限被拒或识别不可用时，仍能用文字继续。 |
| 核对 | 原文可改，草稿显示标题、年月日、星期和 24 小时时间。若今天是 2026-12-21，明晚八点应显示 2026-12-22 周二 20:00。 |
| 纠错 | 可把原文里“八点”改成“九点”再解析，也能直接用时间选择器改为 21:00。只说“明天八点”时先问早上还是晚上。 |
| 同时说了几件事 | 对路线图的三句样例，仅提取“做稳定性测试”。完整原文可见，提示“本次只创建待办，工作日志和作息偏好不会保存”。无法可靠拆分时请用户修改原文或手动填写。 |
| 确认前 | 修改原文会使旧草稿失效。重说、取消、返回和关闭均不新增待办，也不安排提醒。 |
| 确认后 | 显示实际保存的标题和时间，在“待办 → 全部”可核对。保存失败保留草稿。保存成功但提醒失败时说明原因，不能再次插入同一条。 |

### 开发前的问题

- 2026-12-21 用原有 `MockTaskParseRepository` 在本机 JVM 复现，时区为 `Asia/Shanghai`。“明晚八点”得到 08:00，“明天晚上八点”得到 20:00，“明天25:75”被改成 23:59。路线图三句话被合成一条含日志和偏好的待办。
- `voice/VoiceInputSheet.kt` 的 `TaskReviewContent` 只让人改标题。原文和时间只读，编辑内容仅保存在界面里。
- `ui/home/HomeScreen.kt` 调用 `VoiceInputViewModel.addAllTasks`，目前保存后忽略返回值。手动新增会立即调度，首页语音新增缺这一步。应用启动时的提醒重排可能掩盖问题，因此验收时不能重启应用。

## Global Constraints

- Java 21 运行 Gradle，沿用当前 Kotlin、SDK、Compose 和 Room 依赖。不改 Gradle、Manifest、Room schema、迁移和 JSON V1，草稿仅驻留本次会话。
- 不新增模型联网权限、密钥、付费请求、会话历史或埋点。文字解析在本机完成。系统语音识别可能依赖网络，开始识别前说明。无网时文字与原有本地操作可用。
- 仅从用户确认过的草稿创建待办。沿用 `TaskRepository.addTask` 和 `TaskReminderController`，解析器不得访问 DAO 或执行操作。保留已有多条待办、习惯、目标语音和手动录入。
- 沿用现有首页入口，不增底栏、独立聊天页或四个角色。这里的追问仅限当前草稿的时间选择。已保存待办改期、跨会话记忆、未完成主动跟进分开做。
- 保留现有 R9 和产品文档工作区改动。不混做备份恢复、R10 迁移或发布任务。未经用户要求不提交、不推送。

## Review Focus

1. “明晚八点”、跨年和非法时间。展示的日期必须与保存值一致，非法时间不能被静默改写。
2. 一段话包括事实、行动和偏好。保留原文供核对，避免把整段写入待办。
3. 用户改字或关闭后，旧语音回调和慢解析结果不得覆盖新内容。
4. 连点确认、重复识别结果、旋转屏幕和多条部分失败。已成功的条目不因重试重复保存。
5. 通知被关、时间刚过或调度失败。用户能分清“已保存”和“手机能否提醒”。

---

## 实施顺序

下文源码路径相对 `app/src/main/java/com/jimu/app/`，JVM 测试相对 `app/src/test/java/com/jimu/app/`，设备测试相对 `app/src/androidTest/java/com/jimu/app/`。执行前用 `rtk git status -sb` 核对工作区，按项目指南切换到 Java 21。每项先用指定命令跑新增测试，确认失败点，再实现并用同一命令复测。每项改动结束运行 `.\gradlew.bat assembleDebug` 并自查差异。

### 任务 1 · 让时间和行动内容可核对

**文件** 修改 `voice/MockTaskParseRepository.kt`、`voice/TaskDraft.kt`，新增 `voice/MockTaskParseRepositoryTest.kt`。保留 `voice/TaskParseRepository.kt` 的接口。

**接口** 继续调用 `suspend fun parseTasks(text: String): List<TaskDraft>`。给解析器注入 `Clock`，默认按设备时区取时。给 `TaskDraft` 增加默认值为 null 的 `timeIssue: TaskTimeIssue?`，区分 `AMBIGUOUS`、`INCOMPLETE`、`INVALID`。无时间且无提醒意图的普通待办允许无提醒保存。

- [x] 用固定时钟编写 `tomorrowEveningUsesLocalDate`、`ambiguousOrInvalidTimeNeedsChoice`、`mixedSpeechKeepsOnlyAction`、`twoExplicitTasksStaySeparate`。覆盖“明晚八点半”、数字时间、跨年和已有多条录入。

```kotlin
// 在 runTest 中用北京时间 2026-12-31 23:50 作为基准。
val zone = ZoneId.of("Asia/Shanghai")
val parser = MockTaskParseRepository(Clock.fixed(Instant.parse("2026-12-31T15:50:00Z"), zone))
val draft = parser.parseTasks("昨晚解决了串口丢包。明晚八点提醒我做稳定性测试。这周尽量十一点前睡。").single()
assertEquals("做稳定性测试", draft.title)
assertEquals(LocalDateTime.of(2027, 1, 1, 20, 0).atZone(zone).toInstant().toEpochMilli(), draft.dueDateMillis)
assertEquals(TaskTimeIssue.AMBIGUOUS, parser.parseTasks("明天八点开会").single().timeIssue)
assertEquals(TaskTimeIssue.INVALID, parser.parseTasks("明天25:75开会").single().timeIssue)
assertEquals(2, parser.parseTasks("明早八点开会，明晚九点交报告").size)
```

- [x] 运行 `.\gradlew.bat testDebugUnitTest --tests "*MockTaskParseRepositoryTest"`，确认旧规则失败或缺新接口。
- [x] 同一次解析只取一次当前时间。统一处理“明晚”“今晚”“晚上”的整点、半点和冒号格式。去掉非法时分的截断。只说时刻但没说日期，或有提醒意图但缺时刻时请求补全。“明天八点”暂存明日 08:00 和 `AMBIGUOUS`，界面用这个日期提供 08:00 和 20:00 两个选项，选定之前禁止提交。
- [x] 按标点识别独立分句。对混合样例仅保留明确的提醒分句，范围不明时返回空列表进入手动整理。保留明确多条行动。不要用整段原文作为自动保存的兜底标题。
- [x] 重跑测试，要求全部通过，核对已有 `TaskParseRepository` 调用方仍能编译。

### 任务 2 · 保存成功后立即安排提醒

**文件** 新增 `voice/VoiceTaskCreator.kt` 和 `voice/VoiceTaskCreatorTest.kt`。复用 `data/repository/TaskRepository.kt`、`reminder/TaskReminderController.kt` 和 `reminder/TaskReminderPlan.kt`，不修改备份使用的提醒接口。

**接口** `VoiceTaskCreator` 接收 `insert: suspend (String, Long?) -> TaskEntity?`、`reminders: TaskReminderController` 和 `nowMillis: () -> Long`。提供 `suspend fun create(draft: TaskDraft): TaskCreationResult`。结果为 `NotSaved(reason: String)` 或 `Saved(task: TaskEntity, reminder: ReminderStatus)`，提醒状态分 `NONE`、`REQUESTED`、`FAILED`。

- [x] 编写 `schedulesOnlyAfterInsert`、`invalidDraftNeverInserts`、`insertFailureNeverSchedules`、`alarmFailureStillReturnsSaved`、`noTimeSkipsAlarm`。用假插入函数、记录调用的提醒控制器和固定时间，覆盖返回 null、抛异常及保存期间到期。

```kotlin
// 假插入返回 id = 42，控制器记录顺序，第二个独立用例让调度抛出异常。
assertEquals(listOf("insert", "schedule:42"), events)
assertEquals(ReminderStatus.REQUESTED, (result as TaskCreationResult.Saved).reminder)
assertEquals(ReminderStatus.FAILED, (alarmFailure as TaskCreationResult.Saved).reminder)
assertEquals(0, invalidDraftInsertCount)
assertEquals(0, failedInsertScheduleCount)
```

- [x] 运行 `.\gradlew.bat testDebugUnitTest --tests "*VoiceTaskCreatorTest"`，确认缺少创建逻辑。
- [x] 写入前检查标题非空、时间已澄清、指定时间仍在未来。经用户明确清除时间后允许无提醒保存。插入返回空或失败时保留可重试草稿，协程取消继续抛出。
- [x] 仅将插入返回的实体传入 `TaskReminderPlan.fromTask` 和 `schedule`。无时间直接返回 `NONE`。有时间但已错过、ID 不可用或调度抛错，保留 ID 并返回 `FAILED`。调度成功只报告已提交系统。沿用现有非精确降级，批量确认时不反复打开授权页面。
- [x] 重跑测试，核对保存成功后所有提醒异常都不会变成“重新创建”。

### 任务 3 · 让语音、文字和确认共用同一份草稿

**文件** 修改 `viewmodel/VoiceInputViewModel.kt` 及同文件的 Factory、`voice/VoiceInputState.kt`、`voice/AndroidSpeechToTextRepository.kt`。同步调整 `ui/home/HomeScreen.kt` 和 `voice/VoiceInputSheet.kt` 的回调与状态分支。新增 `viewmodel/VoiceInputViewModelTest.kt`。

**接口** 在原 ViewModel 提供 `editTranscript(text: String)`、`parseTranscript()`、`startManualDraft()`、`editDraft(index: Int, draft: TaskDraft)`、`confirmTasks(revision: Long)`。为待办增加编辑、保存中和结果状态，`TaskReview` 持有原文、草稿列表和 `revision: Long`。Factory 绑定 `app.taskRepository::addTask` 与 `app.taskReminderScheduler` 构造任务 2 的创建器，向 ViewModel 传入 `createTask: suspend (TaskDraft) -> TaskCreationResult`。测试注入模拟解析器和创建函数，习惯及目标在 Factory 用现有 Repository 的方法引用接入。

- [x] 编写 `typedCorrectionInvalidatesOldDraft`、`cancelDropsLateResponse`、`duplicateConfirmWritesOnce`、`retrySkipsSavedRows`、`parseFailureRetainsInput`。使用 `runTest` 和可延迟返回的模拟语音与解析响应，验证取消、离线、空结果、异常、重复回调及时间纠正。

```kotlin
// 将 20:00 改成 21:00 后，先模拟过期按钮，再连点当前按钮。
vm.confirmTasks(oldRevision)
advanceUntilIdle()
assertTrue(inserted.isEmpty())
vm.confirmTasks(currentRevision)
vm.confirmTasks(currentRevision)
advanceUntilIdle()
assertEquals(listOf(expectedNinePm), inserted.map { it.dueDate })
assertEquals(1, scheduledIds.size)
```

- [x] 运行 `.\gradlew.bat testDebugUnitTest --tests "*VoiceInputViewModelTest"`，确认旧实现无法通过上述检查。
- [x] 对每次录音与解析分配本次会话内的标识。取消或重说使旧回调失效，识别器的部分文本和结束标记按次隔离。仅接收一次结束结果。捕获到部分文本后发生错误时保留可编辑原文。
- [x] 将待办编辑状态从面板移到 ViewModel。原文修改后重新解析或进入手动填写才能确认，直接改标题或时间只更新草稿版本。取消或解析报错绝不调用创建器。`startManualDraft()` 保留原文供参考，展示一个空白标题和可选的提醒时间。
- [x] 用 `confirmTasks(revision)` 替换面板直接提交列表的 `addAllTasks`。检查版本和全部草稿，启动协程前同步进入保存中。已成功项保留结果，只给未写入项提供重试。保存中阻止二次确认和误取消。防重范围为当前会话，不按标题全局去重，不承诺进程被杀后的自动重试。
- [x] 重跑测试。另验证两条中第二条保存失败时重试只写第二条，已保存但调度失败的待办不参与重试。重复识别、切换到习惯或目标后旧回调都不触发待办写入。

### 任务 4 · 在现有面板完成纠错与验收

**文件** 修改 `voice/VoiceInputSheet.kt`、`ui/home/HomeScreen.kt`，将待办表单放入 `voice/TaskDraftEditor.kt`。新增设备测试 `voice/VoiceTaskSheetTest.kt`。测试直接给面板传模拟状态和记录回调，不接触个人数据库。

**接口** 面板将编辑事件传给任务 3 的方法。日期和时间使用现有待办页同款系统选择器。保存结果根据任务 2 的 `TaskCreationResult` 显示，不新增导航。

- [x] 编写 `canTypeWithoutMicrophone`、`unresolvedTimeBlocksConfirm`、`savingBlocksRepeatClick` 和 `savedButAlarmFailedShowsWarning`。断言“输入文字”可点击、未澄清时“确认添加”不可用、保存中无法再次提交、已写入时显示实际结果。

```kotlin
// 分别在时间待澄清、提醒失败两种界面状态下检查。
rule.onNodeWithText("确认添加").assertIsNotEnabled()
rule.onNodeWithText("待办已保存，提醒未安排").assertIsDisplayed()
```

- [x] 在测试设备运行下方指定的面板测试，确认旧界面无法完成操作。若设备不可用，先编译仪器测试 APK，将运行结果标为待验。
- [x] 待办入口和识别失败页均提供文字入口。显示原文、重新解析、标题、具体日期时间、修改与取消提醒。时间不清楚时给出早晚或补选时间的选项。保留不带时间的普通待办。保证键盘弹起时可滚动至确认按钮。
- [x] 显示实际成功条数和未保存条目，保存成功后可关闭并在“全部”核对。对 `REQUESTED` 检查系统和待办通道的通知开关，关闭时提示“待办已保存，通知未开启”。现有 `schedule` 没有返回实际调度模式，只提示“提醒已交给系统，可能延迟”。对 `FAILED` 提示通过待办编辑页重新设置时间，不引导再次创建。
- [x] 旋转屏幕后保留面板、当前类型与未提交的修改。页面重建不得触发保存。复测原手动新增、习惯、目标及多条语音路径。
- [x] 完成以下构建和验收。按实际结果更新 [事实快照](../../../FACT_REPORT.md) 和 [开发日志](../../../DEV_LOG.md)，区分已通过、编译通过但未运行、仍待真机验证。

## 如何判断本窗口完成

```powershell
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug assembleDebugAndroidTest
.\gradlew.bat connectedDebugAndroidTest "-Pandroid.testInstrumentationRunnerArguments.class=com.jimu.app.voice.VoiceTaskSheetTest"
```

前两项要求 `BUILD SUCCESSFUL` 且 JVM 测试零失败。第三项需记录实际设备、执行数和失败数。无设备或安装受限时保留待验标记，不能用编译结果代替真机结果。

| 手机或模拟器操作 | 通过条件 |
| --- | --- |
| 从首页录入样例，检查 20:00，改为 21:00，旋转屏幕再取消 | 编辑保留，取消后新增 0 条，调度 0 次 |
| 重新输入，纠正时间后连点确认 | “全部”仅新增一条，标题与时间正确，原 20:00 无提醒 |
| 输入三句混合样例，检查后确认 | 只出现一条测试待办，未保存日志、偏好或习惯 |
| 拒绝录音或断网，用文字继续 | 已有文字不丢失，仍能手动确认。无需模型配置 |
| 开启通知及精确闹钟权限，把测试时间调至未来 2–3 分钟并确认，直接回桌面锁屏 | 不重启应用，核对实际通知时间和标题，只收到一次。另测关闭通知与非精确模式，分别记录提示和延迟 |

**交付物** 为可安装的 Debug APK、测试结果、真机验收记录或明确的待验清单。到期通知仅提醒一次，未完成时的再次询问属于 A4。

### 2026-12-21 验收记录

- 含未提交 R9 改动的工作区通过 126 项 JVM 测试和 12 项 Android 14 模拟器测试。已生成 Debug APK。中文混合输入、纠错、确认用面板和真实 ViewModel 验证，写入回调用测试记录替代。
- 在临时 Pixel 6 模拟器中从首页实际录入并旋转屏幕。连点确认后只保存一条，系统登记一个闹钟，锁屏期间触发一次，通知标题正确。断网、拒绝录音、关闭通知及非精确调度路径已验证。非精确调度只核对登记，未测实际延迟。
- 语音路径以模拟转写回调验证状态变化。尚未在实体手机验证中文麦克风、厂商后台限制和通知声音。请在实机沿用上表复验。
- 本次没有向外部模型发送内容。下一步的真实模型验证需单独授权。

## 下个窗口从哪里接

| 后续窗口 | 一次只解决一个问题 | 收口标准 |
| --- | --- | --- |
| 2 · A1 真实模型 | 接入 DeepSeek，让它从文字生成同一种草稿，隔离供应商配置 | 默认关闭。先说明接收方、发送文字范围、费用和限制，经授权后用一条非敏感样例验证。关闭、超时、无额度均保留文字和本地操作，密钥不进日志、备份或源码 |
| 3 · A2 查询与改期 | 用户主动说“还在加班，把测试推迟” | 查找原待办，有多条就让用户选择。展示新旧时间，确认后更新同一条并撤销旧提醒。取消保持原样 |
| 4 · A3 临时偏好 | “这周尽量十一点前睡”可经认可保留到周末 | 可查看、纠正、删除、到期失效。先明确数据迁移和旧备份恢复策略 |
| 5 · A4 主动跟进 | 用户没打开 App 时，按授权询问未完成事项 | 支持静默、暂停、限频，确认才改期，离线保留原提醒 |

R9 真机复验与 R10 数据库整改各自独立。第一版可用后自用一周，手记纠错次数、重复或误写、漏提醒和打扰次数。接入真实服务后补记实际花费，再调整后续优先级。
