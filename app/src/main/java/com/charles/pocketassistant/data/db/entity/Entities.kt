package com.charles.pocketassistant.data.db.entity

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(tableName = "items")
data class ItemEntity(
    @PrimaryKey val id: String,
    val type: String,
    val sourceApp: String?,
    val localUri: String?,
    val thumbnailUri: String?,
    val rawText: String,
    val createdAt: Long,
    val classification: String?
)

@Entity(
    tableName = "ai_results",
    foreignKeys = [
        ForeignKey(
            entity = ItemEntity::class,
            parentColumns = ["id"],
            childColumns = ["itemId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("itemId")]
)
data class AiResultEntity(
    @PrimaryKey val id: String,
    val itemId: String,
    val modeUsed: String,
    val summary: String,
    val extractedJson: String,
    val modelName: String,
    val createdAt: Long
)

@Entity(
    tableName = "tasks",
    indices = [Index("itemId")]
)
data class TaskEntity(
    @PrimaryKey val id: String,
    val itemId: String?,
    val title: String,
    val details: String?,
    val dueAt: Long?,
    val isDone: Boolean,
    val createdAt: Long,
    // --- Round-1 recurrence columns (all defaulted so existing call sites keep compiling) ---
    /** Recurrence mode, stored as [com.charles.pocketassistant.data.recurrence.Recurrence] enum name. */
    val recurrence: String = "NONE",
    /** IANA time-zone id (e.g. "America/New_York") for the wall-time anchor. Null = device default. */
    val timeZone: String? = null,
    /**
     * Current occurrence of a recurring task: ISO local date-time with seconds,
     * e.g. "2027-03-15T09:00:00". This is what Upcoming/Today show; completing a
     * recurring task advances it to the next occurrence. Null for one-off tasks.
     */
    val dueAtLocal: String? = null,
    /**
     * Round-2 anchor column: the UNMUTABLE wall-time anchor of a recurring task
     * (full ISO local date-time with seconds, e.g. "2028-02-29T17:29:29").
     * Occurrences are always computed from this value, never from [dueAtLocal],
     * so completing a task can never erode the anchor (the round-1 bug). Null
     * means "anchor is [dueAtLocal]" for rows created before this column.
     * Stored NULL for one-off (recurrence=NONE) tasks.
     */
    val recurrenceAnchor: String? = null,
    /** Policy for ANNUAL anchors on Feb 29: stored as [com.charles.pocketassistant.data.recurrence.Feb29Policy] enum name. */
    val feb29Policy: String = "FEB_28",
    /** Last modification timestamp; updated by setDone and any recurring-advance write. */
    val updatedAt: Long = 0L,
    /** When the task was completed (null while open). */
    val completedAt: Long? = null,
    /**
     * Round-3 alarm snooze: epoch millis until which the alarm for this task is
     * suppressed; null when not snoozed. Set when the user hits Snooze on an
     * alarm; cleared when the snooze expires or is handled. Never touches
     * [dueAtLocal], [recurrenceAnchor] or completion state.
     */
    @ColumnInfo(name = "snoozedUntilMillis", defaultValue = "NULL")
    val snoozedUntilMillis: Long? = null,
    /**
     * Round-17: Task list name. Tasks can be grouped into lists for organization
     * and filtering. Null means "no list" (uncategorized). List names are case-sensitive
     * but list colors are derived from a deterministic hash of the lowercase name.
     */
    @ColumnInfo(name = "listName", defaultValue = "NULL")
    val listName: String? = null
)

@Entity(
    tableName = "reminders",
    indices = [Index("itemId")]
)
data class ReminderEntity(
    @PrimaryKey val id: String,
    val itemId: String?,
    val title: String,
    val remindAt: Long,
    val createdAt: Long
)

@Entity(tableName = "chat_threads")
data class ChatThreadEntity(
    @PrimaryKey val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long
)

@Entity(
    tableName = "chat_messages",
    foreignKeys = [
        ForeignKey(
            entity = ChatThreadEntity::class,
            parentColumns = ["id"],
            childColumns = ["threadId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("threadId")]
)
data class ChatMessageEntity(
    @PrimaryKey val id: String,
    val threadId: String,
    val role: String,
    val text: String,
    val createdAt: Long,
    val actionsJson: String,
    val referencesJson: String
)
