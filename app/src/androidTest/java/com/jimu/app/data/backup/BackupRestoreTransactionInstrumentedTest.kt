package com.jimu.app.data.backup

import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.jimu.app.data.local.AppDatabase
import com.jimu.app.data.local.entity.GoalEntity
import com.jimu.app.data.local.entity.GoalStepEntity
import com.jimu.app.data.local.entity.HabitEntity
import com.jimu.app.data.local.entity.HabitRecordEntity
import com.jimu.app.data.local.entity.ReviewEntity
import com.jimu.app.data.local.entity.TaskEntity
import com.jimu.app.data.repository.TaskRepository
import java.io.Closeable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackupRestoreTransactionInstrumentedTest {

    @Test
    fun insertFailureRollsBackDeletionOfOldData() = withFixture { fixture ->
        runBlocking {
            fixture.database.taskDao().insertTask(
                TaskEntity(id = 7L, title = "old task")
            )
            fixture.database.openHelper.writableDatabase.execSQL(
                """
                CREATE TRIGGER force_restore_failure
                BEFORE INSERT ON tasks
                WHEN NEW.title = '__force_restore_failure__'
                BEGIN
                    SELECT RAISE(ABORT, 'forced restore failure');
                END
                """.trimIndent()
            )
            val validated = validPayload(
                instrumentedPayload(
                    taskId = 100L,
                    title = "__force_restore_failure__"
                )
            )

            val result = fixture.repository.restoreValidatedPayload(validated)

            assertTrue(result is RestoreDatabaseResult.RestoreFailed)
            val tasks = fixture.database.taskDao().getAllTasksForBackup()
            assertEquals(listOf(7L), tasks.map { it.id })
            assertEquals("old task", tasks.single().title)
        }
    }

    @Test
    fun explicitRestoredIdAdvancesSqliteAutoincrementSequence() = withFixture { fixture ->
        runBlocking {
            val validated = validPayload(instrumentedPayload(taskId = 100L, title = "restored"))

            val restore = fixture.repository.restoreValidatedPayload(validated)
            val added = TaskRepository(fixture.database.taskDao()).addTask("new task")

            assertTrue(restore is RestoreDatabaseResult.Success)
            assertTrue(added != null)
            assertTrue(added!!.id > 100L)
            assertEquals(
                listOf(100L, added.id),
                fixture.database.taskDao().getAllTasksForBackup().map { it.id }
            )
        }
    }

    @Test
    fun successfulRestoreReplacesEveryTableAndReportsCounts() = withFixture { fixture ->
        runBlocking {
            fixture.database.taskDao().insertTask(TaskEntity(id = 1L, title = "old task"))
            fixture.database.habitDao().insertHabit(HabitEntity(id = 2L, name = "old habit"))
            fixture.database.habitDao().insertHabitRecord(
                HabitRecordEntity(id = 3L, habitId = 2L, recordDate = "2026-06-17")
            )
            fixture.database.goalDao().insertGoal(GoalEntity(id = 4L, title = "old goal"))
            fixture.database.goalDao().insertGoalStep(
                GoalStepEntity(id = 5L, goalId = 4L, title = "old step")
            )
            fixture.database.reviewDao().insertReview(
                ReviewEntity(
                    id = 6L,
                    reviewDate = "2026-06-17",
                    summary = "old review",
                    problems = "",
                    tomorrowFocus = ""
                )
            )
            val payload = fullInstrumentedPayload()

            val result = fixture.repository.restoreValidatedPayload(validPayload(payload))

            assertTrue(result is RestoreDatabaseResult.Success)
            val success = result as RestoreDatabaseResult.Success
            assertEquals(ImportedCounts(1, 1, 1, 1, 1, 1), success.importedCounts)
            assertEquals(listOf(1L), success.oldTaskIds)
            assertEquals(listOf(101L), fixture.database.taskDao().getAllTasksForBackup().map { it.id })
            assertEquals(listOf(201L), fixture.database.habitDao().getAllHabitsForBackup().map { it.id })
            assertEquals(
                listOf(202L),
                fixture.database.habitDao().getAllHabitRecordsForBackup().map { it.id }
            )
            assertEquals(listOf(301L), fixture.database.goalDao().getAllGoalsForBackup().map { it.id })
            assertEquals(
                listOf(302L),
                fixture.database.goalDao().getAllGoalStepsForBackup().map { it.id }
            )
            assertEquals(
                listOf(401L),
                fixture.database.reviewDao().getAllReviewsForBackup().map { it.id }
            )
        }
    }

    private fun validPayload(payload: AppBackupPayloadV1): ValidatedBackupPayload {
        return (BackupValidator.validate(payload) as BackupValidationResult.Valid).validated
    }

    private fun withFixture(block: (RoomFixture) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = Room.inMemoryDatabaseBuilder(
            context,
            AppDatabase::class.java
        ).allowMainThreadQueries().build()
        val fixture = RoomFixture(
            database = database,
            repository = BackupRepository(
                transactionRunner = RoomBackupTransactionRunner(database),
                taskDao = database.taskDao(),
                habitDao = database.habitDao(),
                goalDao = database.goalDao(),
                reviewDao = database.reviewDao()
            )
        )

        fixture.use { block(it) }
    }

    private fun fullInstrumentedPayload(): AppBackupPayloadV1 {
        return AppBackupPayloadV1(
            meta = BackupMetaV1(
                exportedAt = 1_800_000_000_000L,
                appPackage = BACKUP_APP_PACKAGE,
                appVersionName = "1.0",
                appVersionCode = 1L
            ),
            tasks = listOf(
                TaskBackupV1(
                    id = 101L,
                    title = "restored task",
                    description = null,
                    dueDate = null,
                    isCompleted = false,
                    createdAt = 10L,
                    updatedAt = 11L
                )
            ),
            habits = listOf(
                HabitBackupV1(
                    id = 201L,
                    name = "restored habit",
                    description = null,
                    createdAt = 12L
                )
            ),
            habitRecords = listOf(
                HabitRecordBackupV1(
                    id = 202L,
                    habitId = 201L,
                    recordDate = "2026-06-18",
                    createdAt = 13L
                )
            ),
            goals = listOf(
                GoalBackupV1(
                    id = 301L,
                    title = "restored goal",
                    description = null,
                    createdAt = 14L,
                    updatedAt = 15L
                )
            ),
            goalSteps = listOf(
                GoalStepBackupV1(
                    id = 302L,
                    goalId = 301L,
                    title = "restored step",
                    isCompleted = true,
                    createdAt = 16L,
                    updatedAt = 17L
                )
            ),
            reviews = listOf(
                ReviewBackupV1(
                    id = 401L,
                    reviewDate = "2026-06-18",
                    type = "daily",
                    summary = "restored review",
                    problems = "",
                    tomorrowFocus = "",
                    mood = null,
                    completedTaskSnapshot = 1,
                    checkedHabitSnapshot = 1,
                    createdAt = 18L,
                    updatedAt = 19L
                )
            )
        )
    }
}

private data class RoomFixture(
    val database: AppDatabase,
    val repository: BackupRepository
) : Closeable {
    override fun close() {
        database.close()
    }
}
