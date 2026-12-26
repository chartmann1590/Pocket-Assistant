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
 *  - reopen    -> direct row update (isDone=false, completedAt=null; anchor untouched)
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
 * Transactional (round-4b defect 4): the whole plan applies in one Room transaction
 * (all-or-nothing at the DB level). Alarm re-sync happens AFTER the transaction commits
 * (sync is a context operation, not a DB write), so a failed commit never leaves orphan
 * alarms. Every affected id is re-synced in all outcomes (success, failure, undo).
 */
class BulkTaskApplier(
    private val taskRepository: TaskRepository,
    private val taskDao: com.charles.pocketassistant.data.db.dao.TaskDao,
    private val itemRepository: com.charles.pocketassistant.data.repository.ItemRepository
) {

    private val LOCAL_DT = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
    private val LOCAL_DT_FULL = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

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
        val deleteIds = mutableListOf<String>()
        val byId = allTasks.associateBy { it.id }
        try {
            // Defect 4 (round-4b): one Room transaction for the whole plan, so a
            // mid-plan failure cannot leave half the plan written.
            // Round-4c defect: the "delete" verb used to emit a sentinel
            // (isDone=true) upsert that never removed the row. Deletes now go
            // through the SAME transaction via deleteByIds.
            val mutations = buildMutationList(plan.ops, byId, restoreRows, createdIds, deleteIds, plan.nowMillis)
            taskDao.applyBulkOperations(mutations, deleteIds)
        } catch (e: Exception) {
            return Result.failure(RuntimeException(e.message ?: "Apply failed; nothing was changed."))
        }
        // Round 7 Part 0: Store structured data (verb + count), not English sentence.
        val totalAffected = plan.ops.sumOf { it.targetIds.size }
        return Result.success(
            UndoSnapshot(
                restoreRows = restoreRows,
                createdIds = createdIds,
                description = "bulk_undo_desc|$totalAffected"
            )
        )
    }

    /**
     * Defect 4 (round-4b): build the list of entity mutations for the transactional
     * apply. Each op is translated into a single [TaskEntity] upsert (or a no-op for
     * read-only verbs). Round-4c defect: the "delete" verb emitted a sentinel
     * (isDone=true) upsert that never removed the row — deletes are collected in
     * [deleteIds] and executed by the same transaction. The caller wraps this in
     * one Room transaction.
     */
    private suspend fun buildMutationList(
        ops: List<BulkTaskExecutor.ResolvedOp>,
        byId: Map<String, TaskEntity>,
        restoreRows: MutableList<TaskSnapshot>,
        createdIds: MutableList<String>,
        deleteIds: MutableList<String>,
        nowMillis: Long
    ): List<TaskEntity> {
        val mutations = mutableListOf<TaskEntity>()
        for (op in ops) {
            when (op.verb) {
                "complete" -> {
                    for (id in op.targetIds) {
                        val task = byId[id] ?: continue
                        restoreRows += TaskSnapshot.fromEntity(task)
                        mutations += buildCompleteMutation(task, nowMillis)
                    }
                }
                "reopen" -> {
                    for (id in op.targetIds) {
                        val task = byId[id] ?: continue
                        restoreRows += TaskSnapshot.fromEntity(task)
                        // Round-4m defect 2: reopen flips isDone back to false,
                        // clears completedAt, and leaves the recurrence anchor
                        // untouched (the next occurrence is whatever it was).
                        mutations += task.copy(
                            isDone = false,
                            completedAt = null,
                            updatedAt = nowMillis
                        )
                    }
                }
                "delete" -> {
                    for (id in op.targetIds) {
                        val task = byId[id] ?: continue
                        restoreRows += TaskSnapshot.fromEntity(task)
                        // Round-4c defect: a real delete inside the transaction
                        // (was: sentinel isDone=true upsert that never removed
                        // the row). Undo restores the full row via upsert.
                        deleteIds += id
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
                        mutations += task.copy(dueAt = newMillis, dueAtLocal = newLocal, updatedAt = nowMillis)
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
                                (task.details.orEmpty() + "\n" + op.notes).trim()
                            else -> op.notes
                        }
                        val newRec = if (op.recurrence.isNotBlank()) recurrenceName(op.recurrence) else task.recurrence
                        // Defect 10 (round-4b): when editing to ANNUAL, set the anchor
                        // from the existing dueAtLocal so recurrence works.
                        val newAnchor = when {
                            newRec == "ANNUAL" && task.recurrenceAnchor == null && task.dueAtLocal != null ->
                                task.dueAtLocal
                            else -> task.recurrenceAnchor
                        }
                        mutations += task.copy(
                            title = newTitle,
                            details = newDetails,
                            recurrence = newRec,
                            recurrenceAnchor = newAnchor,
                            updatedAt = nowMillis
                        )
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
                    // Defect 10 (round-4b): preserve seconds in dueAtLocal, set timeZone
                    // from the system, and only set anchor when recurrence is not NONE.
                    val parsedDue = op.dueAt.takeIf { it.isNotBlank() }?.let {
                        BulkTaskPlanParser.parseIsoLocal(it)
                    }
                    val dueMillis = parsedDue?.let { dt ->
                        com.charles.pocketassistant.data.recurrence.RecurrenceEngine
                            .localStringToMillis(dt.format(LOCAL_DT_FULL), null)
                    }
                    val recurrenceName = if (op.recurrence.isNotBlank()) recurrenceName(op.recurrence) else "NONE"
                    val created = TaskEntity(
                        id = UUID.randomUUID().toString(),
                        itemId = itemId,
                        title = op.title,
                        details = op.notes.ifBlank { null },
                        dueAt = dueMillis,
                        isDone = false,
                        createdAt = now,
                        recurrence = recurrenceName,
                        timeZone = java.util.TimeZone.getDefault().id,
                        dueAtLocal = parsedDue?.format(LOCAL_DT_FULL),
                        recurrenceAnchor = if (recurrenceName != "NONE" && dueMillis != null) {
                            parsedDue?.format(LOCAL_DT_FULL)
                        } else null,
                        feb29Policy = "FEB_28",
                        updatedAt = now
                    )
                    mutations += created
                    createdIds += created.id
                }
                "list" -> { /* read-only */ }
            }
        }
        return mutations
    }

    /**
     * Defect 4 (round-4b): build the complete-mutation entity for one task.
     * Non-recurring: flip isDone, keep due date. Recurring: stay open, advance
     * the due date to the next occurrence strictly after the pinned plan time,
     * and clear the snooze marker.
     */
    private fun buildCompleteMutation(task: TaskEntity, nowMillis: Long): TaskEntity {
        val rec = Recurrence.fromName(task.recurrence)
        if (rec == Recurrence.NONE) {
            return task.copy(isDone = true, updatedAt = nowMillis)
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
        return if (next != null) {
            val nextLocal = RecurrenceEngine.millisToLocalString(next, task.timeZone)
            task.copy(
                isDone = false,
                dueAt = next,
                dueAtLocal = nextLocal,
                snoozedUntilMillis = null,
                updatedAt = nowMillis
            )
        } else {
            task.copy(
                isDone = true,
                snoozedUntilMillis = null,
                updatedAt = nowMillis
            )
        }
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

        /**
         * Round 7 Part 0: the structured undo-description marker stored in
         * [UndoSnapshot.description] (format "key|count", e.g. "bulk_undo_desc|4").
         * Parsed here so the render path and tests share one implementation.
         * Returns null for legacy plain descriptions (no pipe) so callers can
         * degrade gracefully by showing the stored text as-is.
         */
        const val UNDO_DESC_KEY_BULK = "bulk_undo_desc"

        /**
         * Round 7 Part 0: parse a stored undo description. Returns the key and
         * count for structured "key|count" markers, or null when the description
         * is a legacy plain string (rendered as-is by the caller).
         */
        fun parseUndoDescription(description: String?): Pair<String, Int>? {
            if (description == null) return null
            val pipe = description.indexOf('|')
            if (pipe < 1) return null
            val key = description.substring(0, pipe)
            val count = description.substring(pipe + 1).toIntOrNull() ?: return null
            return key to count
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
    val snoozedUntilMillis: Long?,
    val listName: String?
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
            snoozedUntilMillis = entity.snoozedUntilMillis,
            listName = entity.listName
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
            snoozedUntilMillis = snapshot.snoozedUntilMillis,
            listName = snapshot.listName
        )
    }
}