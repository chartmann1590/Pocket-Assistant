package com.charles.pocketassistant.data.db.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.charles.pocketassistant.data.db.entity.AiResultEntity
import com.charles.pocketassistant.data.db.entity.ChatMessageEntity
import com.charles.pocketassistant.data.db.entity.ChatThreadEntity
import com.charles.pocketassistant.data.db.entity.ItemEntity
import com.charles.pocketassistant.data.db.entity.ReminderEntity
import com.charles.pocketassistant.data.db.entity.TaskEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ItemDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(item: ItemEntity)

    @Query("SELECT * FROM items ORDER BY createdAt DESC")
    fun observeAll(): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items WHERE id = :id LIMIT 1")
    fun observeById(id: String): Flow<ItemEntity?>

    @Query("SELECT * FROM items WHERE classification = :classification ORDER BY createdAt DESC")
    fun observeByClassification(classification: String): Flow<List<ItemEntity>>

    @Query("SELECT * FROM items ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<ItemEntity>

    @Query("SELECT COUNT(*) FROM items WHERE sourceApp = :sourceApp")
    suspend fun countBySourceApp(sourceApp: String): Int

    @Query("UPDATE items SET classification = :classification WHERE id = :id")
    suspend fun updateClassification(id: String, classification: String)

    @Query("SELECT * FROM items WHERE rawText LIKE '%' || :query || '%' OR classification LIKE '%' || :query || '%' ORDER BY createdAt DESC")
    fun search(query: String): Flow<List<ItemEntity>>

    @Query("DELETE FROM items WHERE id = :id")
    suspend fun delete(id: String)
}

@Dao
interface AiResultDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(result: AiResultEntity)

    @Query("SELECT * FROM ai_results WHERE itemId = :itemId ORDER BY createdAt DESC LIMIT 1")
    fun observeLatestForItem(itemId: String): Flow<AiResultEntity?>

    @Query("SELECT * FROM ai_results ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecent(limit: Int): List<AiResultEntity>

    @Query("DELETE FROM ai_results WHERE itemId = :itemId")
    suspend fun deleteByItemId(itemId: String)
}

@Dao
interface TaskDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(task: TaskEntity)

    // Round-3c defect F: Today includes OVERDUE open tasks (dueAt < start),
    // not just tasks due inside [start, end). Old query: dueAt >= start AND
    // dueAt < end, so a task due yesterday was in NO tab — upcoming starts at
    // the next day boundary. Overdue work is the most visible kind; hide it
    // nowhere. Undated tasks (dueAt IS NULL) stay in Today as before.
    @Query("SELECT * FROM tasks WHERE isDone = 0 AND (dueAt IS NULL OR dueAt < :end) ORDER BY COALESCE(dueAt, createdAt) ASC")
    fun observeToday(end: Long): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE isDone = 0 AND dueAt >= :from ORDER BY dueAt ASC, createdAt DESC")
    fun observeUpcoming(from: Long): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE isDone = 0 ORDER BY dueAt ASC, createdAt DESC")
    fun observeOpen(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE isDone = 1 ORDER BY createdAt DESC")
    fun observeDone(): Flow<List<TaskEntity>>

    @Query("SELECT * FROM tasks WHERE isDone = 0 ORDER BY COALESCE(dueAt, createdAt) ASC LIMIT :limit")
    suspend fun getOpen(limit: Int): List<TaskEntity>

    @Query("SELECT * FROM tasks ORDER BY createdAt ASC")
    suspend fun getAll(): List<TaskEntity>

    /** Round-20: reactive stream of ALL tasks (open + done) for the Calendar. */
    @Query("SELECT * FROM tasks")
    fun observeAll(): Flow<List<TaskEntity>>

    /** Round-17: distinct non-empty list names (for the Tasks-screen list filter chips). */
    @Query("SELECT DISTINCT listName FROM tasks WHERE listName IS NOT NULL AND listName != '' ORDER BY listName ASC")
    fun observeListNames(): Flow<List<String>>

    @Query("UPDATE tasks SET isDone = :isDone, updatedAt = :updatedAt, completedAt = :completedAt WHERE id = :taskId")
    suspend fun setDone(taskId: String, isDone: Boolean, updatedAt: Long, completedAt: Long?)

    @Query("UPDATE tasks SET dueAt = :dueAt, dueAtLocal = :dueAtLocal, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateRecurringDueAt(taskId: String, dueAt: Long?, dueAtLocal: String?, updatedAt: Long)

    @Query("UPDATE tasks SET recurrence = :recurrence, timeZone = :timeZone, dueAt = :dueAt, dueAtLocal = :dueAtLocal, feb29Policy = :feb29Policy, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateRecurrence(taskId: String, recurrence: String, timeZone: String?, dueAt: Long?, dueAtLocal: String?, feb29Policy: String, updatedAt: Long)

    /** Round-2e defect 2: persist the anchor when it was null so older rows heal. */
    @Query("UPDATE tasks SET recurrenceAnchor = :anchor, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateRecurrenceAnchor(taskId: String, anchor: String, updatedAt: Long)

    @Query("SELECT * FROM tasks WHERE id = :taskId LIMIT 1")
    suspend fun getById(taskId: String): TaskEntity?

    /** Round-3 alarms: all open tasks with a due time, ordered by due date. */
    @Query("SELECT * FROM tasks WHERE isDone = 0 AND dueAt IS NOT NULL ORDER BY dueAt ASC")
    suspend fun getAllOpenWithDue(): List<TaskEntity>

    /** Round-3 snooze: suppress an alarm until [snoozedUntilMillis] (null clears it). */
    @Query("UPDATE tasks SET snoozedUntilMillis = :snoozedUntilMillis WHERE id = :taskId")
    suspend fun setSnoozedUntil(taskId: String, snoozedUntilMillis: Long?)

    @Query("DELETE FROM tasks WHERE itemId = :itemId")
    suspend fun deleteByItemId(itemId: String)

    /**
     * Round-4 bulk engine: delete one task by id (used by bulk delete; undo
     * restores the row via [upsert] from the snapshot).
     */
    @Query("DELETE FROM tasks WHERE id = :taskId")
    suspend fun deleteById(taskId: String)

    /**
     * Round-4 bulk engine: update title/details of one task without touching
     * recurrence/anchor/due fields (bulk edit). dueAtLocal changes go through
     * [updateRecurringDueAt] so the applier keeps one write path per field.
     */
    @Query("UPDATE tasks SET title = :title, details = :details, updatedAt = :updatedAt WHERE id = :taskId")
    suspend fun updateTitleDetails(taskId: String, title: String, details: String?, updatedAt: Long)

    @Query("DELETE FROM tasks")
    suspend fun deleteAll()

    /**
     * Round-2c defect 5: import commit wrapped in a real Room transaction so a
     * partial failure (process death, disk error) cannot leave a half-written
     * import behind. The whole list is inserted (REPLACE) atomically.
     */
    @Transaction
    suspend fun insertAll(tasks: List<TaskEntity>) {
        for (task in tasks) {
            upsert(task)
        }
    }

    /**
     * Round-4b defect 4: one transaction for a whole bulk apply, so a mid-plan
     * failure cannot leave half the plan written. Every mutation inside
     * [com.charles.pocketassistant.ai.tasks.BulkTaskApplier.apply] is executed
     * through this call.
     */
    @Transaction
    suspend fun applyBulkOperations(ops: List<TaskEntity>, deleteIds: List<String> = emptyList()): List<String> {
        val ids = mutableListOf<String>()
        for (op in ops) {
            if (op.id.isNotEmpty()) {
                upsert(op)
                ids += op.id
            }
        }
        // Round-4c defect: bulk delete must actually delete rows inside the
        // same transaction (the applier used to emit a sentinel upsert that
        // never removed the row).
        for (id in deleteIds) {
            deleteById(id)
            ids += id
        }
        return ids
    }

    /**
     * Round-4b defect 4: delete many tasks in one transaction (bulk delete), so
     * a partial failure cannot leave half the deletes applied.
     */
    @Transaction
    suspend fun deleteByIds(ids: List<String>) {
        for (id in ids) {
            deleteById(id)
        }
    }

    /**
     * Round-4b defect 4: complete many tasks in one transaction.
     */
    @Transaction
    suspend fun setDoneForMany(ids: List<String>, done: Boolean, updatedAt: Long) {
        for (id in ids) {
            setDone(id, done, updatedAt, updatedAt)
        }
    }
}

@Dao
interface ReminderDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(reminder: ReminderEntity)

    @Query("SELECT * FROM reminders ORDER BY remindAt ASC")
    fun observeAll(): Flow<List<ReminderEntity>>

    @Query("SELECT * FROM reminders WHERE remindAt >= :from ORDER BY remindAt ASC LIMIT :limit")
    suspend fun getUpcoming(from: Long, limit: Int): List<ReminderEntity>

    @Query("DELETE FROM reminders WHERE itemId = :itemId")
    suspend fun deleteByItemId(itemId: String)
}

@Dao
interface ChatThreadDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(thread: ChatThreadEntity)

    @Query("UPDATE chat_threads SET title = :title, updatedAt = :updatedAt WHERE id = :threadId")
    suspend fun updateMetadata(threadId: String, title: String, updatedAt: Long)

    @Query("SELECT * FROM chat_threads ORDER BY updatedAt DESC")
    fun observeAll(): Flow<List<ChatThreadEntity>>

    @Query("SELECT * FROM chat_threads ORDER BY updatedAt DESC LIMIT 1")
    suspend fun getLatest(): ChatThreadEntity?

    @Query("SELECT * FROM chat_threads WHERE id = :threadId LIMIT 1")
    suspend fun getById(threadId: String): ChatThreadEntity?

    @Query("DELETE FROM chat_threads WHERE id NOT IN (SELECT DISTINCT threadId FROM chat_messages)")
    suspend fun deleteEmptyThreads()
}

@Dao
interface ChatMessageDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: ChatMessageEntity)

    @Query("SELECT * FROM chat_messages WHERE threadId = :threadId ORDER BY createdAt ASC")
    fun observeForThread(threadId: String): Flow<List<ChatMessageEntity>>

    @Query("SELECT * FROM chat_messages WHERE threadId = :threadId ORDER BY createdAt DESC LIMIT :limit")
    suspend fun getRecentForThread(threadId: String, limit: Int): List<ChatMessageEntity>

    @Query("SELECT * FROM chat_messages WHERE id = :messageId LIMIT 1")
    suspend fun getById(messageId: String): ChatMessageEntity?
}
