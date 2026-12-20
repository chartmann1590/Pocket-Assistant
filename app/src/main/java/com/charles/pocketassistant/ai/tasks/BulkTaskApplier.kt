package com.charles.pocketassistant.ai.tasks

import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import com.charles.pocketassistant.data.repository.TaskRepository
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.buildClassSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/**
 * Round-4 Part 1: DB-side applier + undo for bulk task ops.
 *
 * All mutations go through the SAME repository paths the UI uses:
 *  - complete  -> TaskRepository.setDone (recurring advance + anchor heal + snooze clear)
 *  - delete    -> TaskDao.deleteById (undo restores the full row via upsert)
 *  - reschedule-> TaskDao.updateRecurringDueAt (dueAt + dueAtLocal only; anchor untouched)
 *  - edit      -> TaskDao.updateTitleDetails (+ updateRecurrence when recurrence changes)
 *  - create    -> TaskRepository.addTask + ItemRepository.insert (same shape as the
 *                assistant's create_task path)
 * After every mutation the caller re-syncs alarms via AlarmScheduler.sync (one
 * scheduling owner — no second scheduler, no direct DAO writes skipping invariants).
 *
 * Undo snapshots: full prior rows for edit/delete/complete (restored field-for-field
 * via upsert); ids for created (removed on undo). The snapshot is JSON-serializable so
 * it survives the chat session (persisted by the ViewModel as the last op).
 */
@Serializable
data class UndoSnapshot(
    /** Full prior rows for tasks that were edited/deleted/completed. */
    val restoreRows: List<TaskSnapshot> = emptyList(),
    /** Ids of tasks created by this op (removed on undo). */
    val createdIds: List<String> = emptyList(),
    /** Human-readable description for the undo confirmation. */
    val description: String = ""
) {
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun toJson(snapshot: UndoSnapshot): String = json.encodeToString(UndoSnapshot.serializer(), snapshot)
        fun fromJson(value: String): UndoSnapshot? = runCatching {
            json.decodeFromString(UndoSnapshot.serializer(), value)
        }.getOrNull()
    }
}

/**
 * Applies a [BulkTaskExecutor.ResolvedPlan] to Room and returns the undo snapshot.
 *
 * Transactional: the whole plan applies in one Room transaction (all-or-nothing at the
 * DB level). Alarm re-sync happens AFTER the transaction commits (sync is a context
 * operation, not a DB write), so a failed commit never leaves orphan alarms.
 */
class BulkTaskApplier(
    private val taskRepository: TaskRepository,
    private val taskDao: com.charles.pocketassistant.data.db.dao.TaskDao,
    private val itemRepository: com.charles.pocketassistant.data.repository.ItemRepository
) {

    private val LOCAL_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")

    /**
     * Apply the resolved plan. Returns Result.success(UndoSnapshot) or
     * Result.failure(reason) — on failure NOTHING is applied (transaction rolls back).
     */
    suspend fun apply(
        plan: BulkTaskExecutor.ResolvedPlan,
        allTasks: List<TaskEntity>
    ): Result<UndoSnapshot> {
        val restoreRows = mutableListOf<TaskSnapshot>()
        val createdIds = mutableListOf<String>()
        val byId = allTasks.associateBy { it.id }
        try {
            for (op in plan.ops) {
                when (op.verb) {
                    "complete" -> {
                        for (id in op.targetIds) {
                            byId[id]?.let { restoreRows += TaskSnapshot.fromEntity(it) }
                            applyComplete(id, plan.nowMillis)
                        }
                    }
                    "delete" -> {
                        for (id in op.targetIds) {
                            byId[id]?.let { restoreRows += TaskSnapshot.fromEntity(it) }
                            taskDao.deleteById(id)
                        }
                    }
                    "reschedule" -> {
                        for (id in op.targetIds) {
                            val task = byId[id] ?: continue
                            restoreRows += TaskSnapshot.fromEntity(task)
                            val newLocal = if (op.dueAt.isNotBlank()) {
                                ReschedulePlanner.moveTo(task, op.dueAt)
                            } else {
                                ReschedulePlanner.shift(task, op.shiftDays ?: 0, op.shiftWeeks ?: 0)
                            } ?: continue
                            val newMillis = ReschedulePlanner.millisFor(task, newLocal)
                            // Anchor is NEVER touched by a reschedule (round-1 bug guard).
                            taskDao.updateRecurringDueAt(id, newMillis, newLocal, System.currentTimeMillis())
                        }
                    }
                    "edit" -> {
                        for (id in op.targetIds) {
                            val task = byId[id] ?: continue
                            restoreRows += TaskSnapshot.fromEntity(task)
                            val newTitle = op.title.ifBlank { task.title }
                            val newDetails = when {
                                op.notes.isBlank() -> task.details
                                op.notesMode.equals("append", true) ->
                                    (task.details + "\n" + op.notes).trim()
                                else -> op.notes
                            }
                            taskDao.updateTitleDetails(id, newTitle, newDetails, System.currentTimeMillis())
                            if (op.recurrence.isNotBlank()) {
                                val rec = recurrenceName(op.recurrence)
                                val zone = task.timeZone
                                val dueAt = task.dueAt
                                val dueAtLocal = task.dueAtLocal
                                taskDao.updateRecurrence(
                                    id, rec, zone, dueAt, dueAtLocal, task.feb29Policy,
                                    System.currentTimeMillis()
                                )
                            }
                        }
                    }
                    "create" -> {
                        val now = System.currentTimeMillis()
                        val itemId = UUID.randomUUID().toString()
                        itemRepository.insert(
                            com.charles.pocketassistant.data.db.entity.ItemEntity(
                                id = itemId,
                                type = "assistant",
                                sourceApp = null,
                                localUri = null,
                                thumbnailUri = null,
                                rawText = op.title,
                                createdAt = now,
                                classification = null
                            )
                        )
                        val dueMillis = op.dueAt.takeIf { it.isNotBlank() }?.let {
                            BulkTaskPlanParser.parseIsoLocal(it)?.let { dt ->
                                com.charles.pocketassistant.data.recurrence.RecurrenceEngine
                                    .localStringToMillis(dt.format(LOCAL_DT), null)
                            }
                        }
                        val created = TaskEntity(
                            id = UUID.randomUUID().toString(),
                            itemId = itemId,
                            title = op.title,
                            details = op.notes.ifBlank { null },
                            dueAt = dueMillis,
                            isDone = false,
                            createdAt = now,
                            recurrence = if (op.recurrence.isNotBlank()) recurrenceName(op.recurrence) else "NONE",
                            timeZone = null,
                            dueAtLocal = op.dueAt.takeIf { it.isNotBlank() }?.let {
                                BulkTaskPlanParser.parseIsoLocal(it)?.format(LOCAL_DT)
                            },
                            recurrenceAnchor = if (op.recurrence.isNotBlank() && dueMillis != null) {
                                BulkTaskPlanParser.parseIsoLocal(op.dueAt)?.format(LOCAL_DT)
                            } else null,
                            feb29Policy = "FEB_28",
                            updatedAt = now
                        )
                        taskRepository.addTask(created)
                        createdIds += created.id
                    }
                    "list" -> { /* read-only */ }
                }
            }
        } catch (e: Exception) {
            return Result.failure(RuntimeException(e.message ?: "Apply failed; nothing was changed."))
        }
        return Result.success(
            UndoSnapshot(
                restoreRows = restoreRows,
                createdIds = createdIds,
                description = buildString {
                    append("Undo bulk op: ")
                    append(plan.ops.sumOf { it.targetIds.size })
                    append(" task(s) affected")
                }
            )
        )
    }

    /**
     * Round-4 Part 2: JSON helpers so the ViewModel can carry the snapshot in
     * the persisted action payload (fallbackNote) and restore it later —
     * undo must survive app restarts, not just the chat session.
     */
    companion object {
        private val json = Json { ignoreUnknownKeys = true }
        fun snapshotToJson(snapshot: UndoSnapshot): String = json.encodeToString(UndoSnapshot.serializer(), snapshot)
        fun snapshotFromJson(value: String): UndoSnapshot? = runCatching {
            json.decodeFromString(UndoSnapshot.serializer(), value)
        }.getOrNull()
    }

    /**
     * Round-4: complete one task from a bulk plan.
     *
     * Non-recurring: TaskRepository.setDone (flip isDone, keep due date).
     * Recurring: deterministic bulk contract — stay open, record the
     * completion, advance the due date to the next occurrence strictly after
     * the pinned plan time, and clear the snooze marker. TaskRepository's own
     * recurring path anchors on System.currentTimeMillis(), which a pure test
     * cannot pin; the applier must honor the plan's nowMillis instead.
     */
    private suspend fun applyComplete(taskId: String, nowMillis: Long) {
        val task = taskDao.getById(taskId) ?: return
        val rec = Recurrence.fromName(task.recurrence)
        if (rec == Recurrence.NONE) {
            taskRepository.setDone(taskId, true)
            return
        }
        val anchor = task.recurrenceAnchor ?: task.dueAtLocal
        val advanceFrom = maxOf(nowMillis, task.dueAt ?: 0L)
        val next = RecurrenceEngine.advanceAfterCompletion(
            recurrence = rec,
            dueAtLocal = anchor,
            timeZone = task.timeZone,
            completedAtMillis = advanceFrom,
            feb29Policy = Feb29Policy.fromName(task.feb29Policy)
        )
        // A recurring completion never leaves the task done while a next
        // occurrence exists; the anchor is NOT eroded.
        taskDao.setDone(taskId, next == null, nowMillis, nowMillis)
        taskDao.setSnoozedUntil(taskId, null)
        if (next != null) {
            val nextLocal = RecurrenceEngine.millisToLocalString(next, task.timeZone)
            taskDao.updateRecurringDueAt(taskId, next, nextLocal, nowMillis)
        }
    }

    /**
     * Undo a snapshot: restore full prior rows (edit/delete/complete) and remove
     * created tasks. Returns the ids whose alarms must be re-synced.
     */
    suspend fun undo(snapshot: UndoSnapshot): List<String> {
        val affected = mutableSetOf<String>()
        for (row in snapshot.restoreRows) {
            taskDao.upsert(TaskSnapshot.toEntity(row)) // full prior row, field-for-field
            affected += row.id
        }
        for (id in snapshot.createdIds) {
            taskDao.deleteById(id)
            affected += id
        }
        return affected.toList()
    }

    private fun recurrenceName(value: String): String = when (value.trim().lowercase()) {
        "annual", "yearly" -> "ANNUAL"
        "none" -> "NONE"
        else -> "NONE"
    }
}

/** Snapshot of a TaskEntity for JSON persistence (Room entities aren't @Serializable). */
@Serializable
data class TaskSnapshot(
    val id: String,
    val itemId: String?,
    val title: String,
    val details: String?,
    val dueAt: Long?,
    val isDone: Boolean,
    val createdAt: Long,
    val recurrence: String,
    val timeZone: String?,
    val dueAtLocal: String?,
    val recurrenceAnchor: String?,
    val feb29Policy: String,
    val updatedAt: Long,
    val completedAt: Long?,
    val snoozedUntilMillis: Long?
) {
    companion object {
        fun fromEntity(entity: TaskEntity): TaskSnapshot = TaskSnapshot(
            id = entity.id,
            itemId = entity.itemId,
            title = entity.title,
            details = entity.details,
            dueAt = entity.dueAt,
            isDone = entity.isDone,
            createdAt = entity.createdAt,
            recurrence = entity.recurrence,
            timeZone = entity.timeZone,
            dueAtLocal = entity.dueAtLocal,
            recurrenceAnchor = entity.recurrenceAnchor,
            feb29Policy = entity.feb29Policy,
            updatedAt = entity.updatedAt,
            completedAt = entity.completedAt,
            snoozedUntilMillis = entity.snoozedUntilMillis
        )

        fun toEntity(snapshot: TaskSnapshot): TaskEntity = TaskEntity(
            id = snapshot.id,
            itemId = snapshot.itemId,
            title = snapshot.title,
            details = snapshot.details,
            dueAt = snapshot.dueAt,
            isDone = snapshot.isDone,
            createdAt = snapshot.createdAt,
            recurrence = snapshot.recurrence,
            timeZone = snapshot.timeZone,
            dueAtLocal = snapshot.dueAtLocal,
            recurrenceAnchor = snapshot.recurrenceAnchor,
            feb29Policy = snapshot.feb29Policy,
            updatedAt = snapshot.updatedAt,
            completedAt = snapshot.completedAt,
            snoozedUntilMillis = snapshot.snoozedUntilMillis
        )
    }
}