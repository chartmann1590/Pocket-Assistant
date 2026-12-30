package com.charles.pocketassistant.di

import android.content.Context
import android.util.Log
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.work.WorkManager
import com.charles.pocketassistant.ai.parser.AiJsonParser
import com.charles.pocketassistant.billing.BillingRepository
import com.charles.pocketassistant.billing.EntitlementManager
import com.charles.pocketassistant.billing.PlayBillingRepository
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
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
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
    
    /**
     * Round-17 migration: adds `listName` (nullable TEXT) to `tasks` for task
     * list organization. Non-destructive; existing rows get NULL (= no list),
     * matching the Room entity default.
     */
    private val migration5To6 = object : Migration(5, 6) {
        override fun migrate(db: SupportSQLiteDatabase) {
            db.execSQL(com.charles.pocketassistant.data.db.TaskSchemaSql.ALTER_TASKS_V5_TO_V6)
        }
    }

    @Provides
    @Singleton
    fun provideDb(@ApplicationContext context: Context): PocketAssistantDatabase =
        Room.databaseBuilder(context, PocketAssistantDatabase::class.java, "pocket_assistant.db")
            .addMigrations(migration1To2, migration2To3, migration3To4, migration4To5, migration5To6)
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
            .addMigrations(migration1To2, migration2To3, migration3To4, migration4To5, migration5To6)
            .build()

    @Provides fun provideItemDao(db: PocketAssistantDatabase): ItemDao = db.itemDao()
    @Provides fun provideAiDao(db: PocketAssistantDatabase): AiResultDao = db.aiResultDao()
    @Provides fun provideTaskDao(db: PocketAssistantDatabase): TaskDao = db.taskDao()
    @Provides fun provideReminderDao(db: PocketAssistantDatabase): ReminderDao = db.reminderDao()
    @Provides fun provideChatThreadDao(db: PocketAssistantDatabase): ChatThreadDao = db.chatThreadDao()
    @Provides fun provideChatMessageDao(db: PocketAssistantDatabase): ChatMessageDao = db.chatMessageDao()

    @Provides @Singleton fun provideSettingsStore(@ApplicationContext context: Context) = SettingsStore(context)

    // --- Round 6: Play Billing (checklist F) ---
    // Release builds bind PlayBillingRepository exclusively. The debug-only
    // FakeBillingRepository now lives in the unit-test source set, so it is
    // compiled out of every APK by construction (round 7: keeps fake $1.99 /
    // $19.99 price strings out of the release dex).
    @Provides @Singleton
    fun provideBillingRepository(
        @ApplicationContext context: Context,
        entitlementManager: dagger.Lazy<EntitlementManager>,
    ): BillingRepository {
        // Round 25 diagnostics: log installer package and signing certificate.
        logInstallDiagnostics(context)

        val client = com.android.billingclient.api.BillingClient.newBuilder(context)
            .setListener(
                com.android.billingclient.api.PurchasesUpdatedListener { billingResult, purchases ->
                    // Round 24 diagnostics: log when PurchasesUpdatedListener fires.
                    Log.d("PABilling", "PurchasesUpdatedListener: responseCode=${billingResult.responseCode} purchasesCount=${purchases?.size ?: 0}")
                    // Purchases are picked up by the next EntitlementManager
                    // re-verify; the Premium screen refreshes after a purchase.
                }
            )
            .enablePendingPurchases(
                com.android.billingclient.api.PendingPurchasesParams.newBuilder()
                    .enableOneTimeProducts()
                    .enablePrepaidPlans()
                    .build()
            )
            .enableAutoServiceReconnection()
            .build()
        client.startConnection(
            object : com.android.billingclient.api.BillingClientStateListener {
                override fun onBillingSetupFinished(billingResult: com.android.billingclient.api.BillingResult) {
                    // Round 24 diagnostics: log billing setup result.
                    Log.d("PABilling", "onBillingSetupFinished: responseCode=${billingResult.responseCode} debugMessage=${billingResult.debugMessage}")
                    // Round 26 fix (plan B): when setup finishes OK after an
                    // earlier failed/skipped purchase query, the cached
                    // entitlement is unverified — re-query immediately so the
                    // UI shows the real state without waiting for the next
                    // refreshIfNeeded. Uses the SAME singleton EntitlementManager
                    // (injected), so cache + UI state stay consistent. Never
                    // throws (billing setup must not crash the app);
                    // refreshIfNeeded(force=true) bypasses the needsReverify
                    // short-circuit that poisoned the cache in round 25.
                    if (billingResult.responseCode == com.android.billingclient.api.BillingClient.BillingResponseCode.OK) {
                        // Lazy: resolved inside the callback, after the DI graph
                        // is fully built — breaks the EntitlementManager →
                        // BillingRepository → EntitlementManager cycle.
                        MainScope().launch {
                            entitlementManager.get().onBillingReady()
                        }
                    }
                }

                override fun onBillingServiceDisconnected() {
                    // Round 24 diagnostics: log service disconnection.
                    Log.d("PABilling", "onBillingServiceDisconnected")
                    // Auto-reconnection is enabled; isReady() flips false until then.
                }
            }
        )
        return PlayBillingRepository(client)
    }

    @Provides @Singleton
    fun provideEntitlementManager(
        settingsStore: SettingsStore,
        repository: BillingRepository,
    ): EntitlementManager = EntitlementManager(settingsStore, repository)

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

    /**
     * Round 25 diagnostics: log installer package name, signing certificate
     * SHA-256 fingerprint, and Google account count. These help identify why
     * queryPurchases returns empty on release builds despite Play Console
     * showing Processed orders.
     */
    private fun logInstallDiagnostics(context: Context) {
        try {
            // Installer package name (who installed the app).
            val installer = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
                context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getInstallerPackageName(context.packageName)
            }
            Log.d("PABilling", "installDiagnostics: installerPackage=$installer")

            // Signing certificate SHA-256 fingerprint.
            val signatures = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
                val info = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES)
                info.signingInfo?.apkContentsSigners?.map { sig ->
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    digest.digest(sig.toByteArray()).joinToString("") { "%02X".format(it) }
                }
            } else {
                @Suppress("DEPRECATION")
                val info = context.packageManager.getPackageInfo(context.packageName, android.content.pm.PackageManager.GET_SIGNATURES)
                info.signatures?.map { sig ->
                    val digest = java.security.MessageDigest.getInstance("SHA-256")
                    digest.digest(sig.toByteArray()).joinToString("") { "%02X".format(it) }
                }
            }
            Log.d("PABilling", "installDiagnostics: signingCerts=${signatures ?: "null"}")

            // Google account count (multiple accounts can cause billing mismatch).
            val accountManager = android.accounts.AccountManager.get(context)
            val googleAccounts = accountManager.getAccountsByType("com.google")
            Log.d("PABilling", "installDiagnostics: googleAccountCount=${googleAccounts.size}")
        } catch (e: Exception) {
            Log.w("PABilling", "installDiagnostics: failed to read install info", e)
        }
    }
}
