package com.charles.pocketassistant.di

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.work.WorkManager
import com.charles.pocketassistant.ai.parser.AiJsonParser
import com.charles.pocketassistant.data.datastore.SettingsStore
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.data.db.dao.AiResultDao
import com.charles.pocketassistant.data.db.dao.ChatMessageDao
import com.charles.pocketassistant.data.db.dao.ChatThreadDao
import com.charles.pocketassistant.data.db.dao.ItemDao
import com.charles.pocketassistant.data.db.dao.ReminderDao
import com.charles.pocketassistant.data.db.dao.TaskDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Singleton
import okhttp3.OkHttpClient

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    private val migration1To2 = object : Migration(1, 2) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `chat_threads` (
                    `id` TEXT NOT NULL,
                    `title` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `updatedAt` INTEGER NOT NULL,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent()
            )
            db.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `chat_messages` (
                    `id` TEXT NOT NULL,
                    `threadId` TEXT NOT NULL,
                    `role` TEXT NOT NULL,
                    `text` TEXT NOT NULL,
                    `createdAt` INTEGER NOT NULL,
                    `actionsJson` TEXT NOT NULL,
                    `referencesJson` TEXT NOT NULL,
                    PRIMARY KEY(`id`),
                    FOREIGN KEY(`threadId`) REFERENCES `chat_threads`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent()
            )
            db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_threadId` ON `chat_messages` (`threadId`)")
        }
    }

    /**
     * Round-1 migration: adds recurrence/timeZone/dueAtLocal/feb29Policy/
     * updatedAt/completedAt to `tasks`. Non-destructive — only ALTER TABLE ADD
     * COLUMN statements (see [com.charles.pocketassistant.data.db.TaskSchemaSql]).
     * Backfill: updatedAt = createdAt (rows were never edited before this
     * version), completedAt stays NULL, recurrence stays 'NONE' via column
     * default, dueAtLocal/timeZone stay NULL (legacy rows keep their epoch-millis
     * dueAt, which DirectAnswerEngine and the queries still read).
     */
    private val migration2To3 = object : Migration(2, 3) {
        override fun migrate(db: SupportSQLiteDatabase) {
            com.charles.pocketassistant.data.db.TaskSchemaSql.ALTER_TASKS_V2_TO_V3.forEach { db.execSQL(it) }
            db.execSQL("UPDATE `tasks` SET `updatedAt` = `createdAt` WHERE `updatedAt` = 0")
        }
    }

    /**
     * Round-2 migration: adds `recurrenceAnchor` to `tasks` (nullable TEXT,
     * NULL for one-off tasks). Backfill: recurrenceAnchor = dueAtLocal for
     * rows where recurrence != 'NONE', so the pre-v4 dueAtLocal (which was
     * used as the anchor) is preserved for existing recurring tasks.
     * One-off tasks (recurrence = 'NONE') keep NULL.
     */
    private val migration3To4 = object : Migration(3, 4) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(com.charles.pocketassistant.data.db.TaskSchemaSql.ALTER_TASKS_V3_TO_V4)
            db.execSQL(com.charles.pocketassistant.data.db.TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4)
        }
    }

    /**
     * Round-3 migration: adds `snoozedUntilMillis` (nullable INTEGER) to
     * `tasks` for alarm snooze state. Non-destructive; existing rows get NULL
     * (= not snoozed), matching the Room entity default.
     */
    private val migration4To5 = object : Migration(4, 5) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(com.charles.pocketassistant.data.db.TaskSchemaSql.ALTER_TASKS_V4_TO_V5)
        }
    }

    @Provides
    @Singleton
    fun provideDb(@ApplicationContext context: Context): PocketAssistantDatabase =
        Room.databaseBuilder(context, PocketAssistantDatabase::class.java, "pocket_assistant.db")
            .addMigrations(migration1To2, migration2To3, migration3To4, migration4To5)
            .build()

    /**
     * Round-3: Hilt-backed singleton instance for code that runs outside the
     * Hilt graph (receivers, services, schedulers). Same builder and
     * migrations as [provideDb]; Room caches the instance per builder key, so
     * both paths share one database.
     */
    @Singleton
    fun instance(context: Context): PocketAssistantDatabase =
        Room.databaseBuilder(context.applicationContext, PocketAssistantDatabase::class.java, "pocket_assistant.db")
            .addMigrations(migration1To2, migration2To3, migration3To4, migration4To5)
            .build()

    @Provides fun provideItemDao(db: PocketAssistantDatabase): ItemDao = db.itemDao()
    @Provides fun provideAiDao(db: PocketAssistantDatabase): AiResultDao = db.aiResultDao()
    @Provides fun provideTaskDao(db: PocketAssistantDatabase): TaskDao = db.taskDao()
    @Provides fun provideReminderDao(db: PocketAssistantDatabase): ReminderDao = db.reminderDao()
    @Provides fun provideChatThreadDao(db: PocketAssistantDatabase): ChatThreadDao = db.chatThreadDao()
    @Provides fun provideChatMessageDao(db: PocketAssistantDatabase): ChatMessageDao = db.chatMessageDao()

    @Provides @Singleton fun provideSettingsStore(@ApplicationContext context: Context) = SettingsStore(context)
    @Provides @Singleton fun provideParser() = AiJsonParser()
    @Provides
    @Singleton
    fun provideOkHttpClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.MINUTES)
        .writeTimeout(5, TimeUnit.MINUTES)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()
    @Provides @Singleton fun provideWorkManager(@ApplicationContext context: Context): WorkManager = WorkManager.getInstance(context)
}
