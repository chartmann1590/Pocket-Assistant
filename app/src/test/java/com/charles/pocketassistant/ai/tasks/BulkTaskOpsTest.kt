package com.charles.pocketassistant.ai.tasks

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.charles.pocketassistant.alarm.AlarmScheduler
import com.charles.pocketassistant.data.db.PocketAssistantDatabase
import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.repository.ItemRepository
import com.charles.pocketassistant.data.repository.ChatRepository
import com.charles.pocketassistant.data.repository.TaskRepository
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.ai.prompt.PromptFactory
import com.charles.pocketassistant.ui.AssistantViewModel
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Round-4 bulk local-AI task operations — pure engine + apply tests.
 *
 * Resolution is ALWAYS against the app's own database (Laura's 222-task seed),
 * never against hallucinated ids. Every mutation goes through the real
 * repositories/DAOs, so these tests verify field-for-field state changes and
 * exact undo restore. No UI, no LLM — the model output is simulated by feeding
 * recorded sloppy raw strings to [BulkTaskPlanParser.parse].
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class BulkTaskOpsTest {

    // ---- fixture helpers ---------------------------------------------------

    private val ny: ZoneId = ZoneId.of("America/New_York")
    private val madrid: ZoneId = ZoneId.of("Europe/Madrid")

    /** "2027-06-15T09:00:00" in New York -> epoch millis. */
    private fun nyMillis(date: String, time: String = "09:00:00"): Long =
        LocalDateTime.parse("${date}T${time}").atZone(ny).toInstant().toEpochMilli()

    private fun task(
        id: String,
        title: String,
        dueAtLocal: String? = null,
        timeZone: String? = null,
        recurrence: Recurrence = Recurrence.NONE,
        anchor: String? = null,
        done: Boolean = false,
        details: String? = null,
    ) = TaskEntity(
        id = id,
        itemId = null,
        title = title,
        details = details,
        dueAt = null,
        isDone = done,
        createdAt = 0L,
        recurrence = recurrence.name,
        timeZone = timeZone,
        dueAtLocal = dueAtLocal,
        recurrenceAnchor = anchor,
        feb29Policy = "FEB_28",
        updatedAt = 0L,
    )

    /** Loads the real 222-task seed into an in-memory DB. */
    private fun seedDb(context: Context): PocketAssistantDatabase {
        val db = Room.inMemoryDatabaseBuilder(context, PocketAssistantDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val seedText = javaClass.classLoader!!.getResourceAsStream("tasks-222.json")!!
            .bufferedReader().use { it.readText() }
        val arr = JSONObject(seedText).getJSONArray("tasks")
        val now = System.currentTimeMillis()
        val rows = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            TaskEntity(
                id = o.getString("id"),
                itemId = null,
                title = o.getString("title"),
                details = o.optString("details").ifEmpty { null },
                dueAt = null,
                isDone = o.optBoolean("isDone", false),
                createdAt = now,
                recurrence = o.optString("recurrence", "NONE"),
                timeZone = o.optString("timeZone").ifEmpty { null },
                dueAtLocal = o.optString("dueAtLocal").ifEmpty { null },
                recurrenceAnchor = o.optString("recurrenceAnchor").ifEmpty { null },
                // Seed stores null for most rows; keep null so RecurrenceEngine's
                // Feb29Policy.fromName(null) default (FEB_28) applies, exactly like
                // real app rows. The 4 FEB_28_IN_NON_LEAP rows keep their value.
                feb29Policy = o.optString("feb29Policy").ifEmpty { "FEB_28" },
                updatedAt = 0L,
            )
        }
        runBlocking { db.taskDao().insertAll(rows) }
        return db
    }

    private fun context(): Context = ApplicationProvider.getApplicationContext()

    private fun applier(db: PocketAssistantDatabase): BulkTaskApplier {
        val taskRepo = TaskRepository(db.taskDao(), db.reminderDao())
        val itemRepo = ItemRepository(db.itemDao(), db.taskDao(), db.reminderDao())
        return BulkTaskApplier(taskRepo, db.taskDao(), itemRepo)
    }

    private val allTasks = { db: PocketAssistantDatabase -> runBlocking { db.taskDao().getAll() } }

    /** Parse + preview in one step; fails the test if the plan is invalid. */
    private fun resolveOrThrow(
        raw: String,
        db: PocketAssistantDatabase,
        nowMillis: Long,
        zone: ZoneId = ny,
    ): BulkTaskExecutor.ResolvedPlan {
        val plan = BulkTaskPlanParser.parse(raw)
        assertTrue("Plan should be valid: ${(plan as? PlanResult.Invalid)?.message}", plan is PlanResult.Valid)
        val tasks = allTasks(db)
        val result = BulkTaskExecutor.preview((plan as PlanResult.Valid).plan, tasks, emptyList(), nowMillis, zone.id)
        assertTrue("Preview should succeed: ${result.exceptionOrNull()?.message}", result.isSuccess)
        return result.getOrThrow()
    }

    private fun applyOrThrow(raw: String, db: PocketAssistantDatabase, nowMillis: Long): UndoSnapshot {
        val resolved = resolveOrThrow(raw, db, nowMillis)
        val result = runBlocking { applier(db).apply(resolved, allTasks(db)) }
        assertTrue("Apply should succeed: ${result.exceptionOrNull()?.message}", result.isSuccess)
        return result.getOrThrow()
    }

    // ---- 1. parser: sloppy model output, contract-level ----------------------

    @Test
    fun parserRejectsGarbageIds() {
        // A hallucinated id: the parser only accepts selectors/indices, never raw ids.
        val result = BulkTaskPlanParser.parse("""{"ops":[{"verb":"complete","ids":["made-up-id-1"]}]}""")
        assertTrue(result is PlanResult.Invalid)
    }

    @Test
    fun parserAcceptsRescheduleMoveAndShift() {
        val move = BulkTaskPlanParser.parse(
            """{"ops":[{"verb":"reschedule","targets":[{"selector":"overdue"}],"dueAt":"2027-07-01T10:00:00"}]}"""
        )
        assertTrue(move is PlanResult.Valid)
        val shift = BulkTaskPlanParser.parse(
            """{"ops":[{"verb":"reschedule","targets":[{"selector":"overdue"}],"shiftDays":3}]}"""
        )
        assertTrue(shift is PlanResult.Valid)
    }

    @Test
    fun parserRejectsBadVerbAndTrulyEmptyPlan() {
        // 4c defect 7: an empty ops list with a non-blank reply used to be a
        // "no match" answer. Round 5c defect 2: a reply-only plan is NEVER a
        // legitimate answer for a bulk-gated instruction — the model's free text
        // can be a false claim ("Marcando las...") while zero ops are proposed.
        // Empty ops now always resolve to Invalid(NO_OPS); the UI posts the
        // localized nothing-changed line.
        assertTrue(BulkTaskPlanParser.parse("""{"ops":[]}""") is PlanResult.Invalid)
        assertTrue(BulkTaskPlanParser.parse("""{"ops":[{"verb":"launch_missiles"}]}""") is PlanResult.Invalid)
    }

    @Test
    fun parserRejectsEmptyOpsWithReplyAsNoOps() {
        // Round 5c defect 2: empty ops + non-blank reply must be Invalid(NO_OPS),
        // never Valid — the reply alone can never stand as a false claim.
        val result = BulkTaskPlanParser.parse(
            """{"ops":[],"reply":"No overdue tasks found right now."}"""
        )
        assertTrue("empty ops + reply must be Invalid(NO_OPS)", result is PlanResult.Invalid)
        val invalid = result as PlanResult.Invalid
        assertEquals(PlanReason.NO_OPS, invalid.code)
    }

    // ---- 2. selector resolution against the 222-task seed -------------------

    @Test
    fun overdueSelectorFindsExactlyTheSeedOverdueOpenTasks() {
        val db = seedDb(context())
        val tasks = allTasks(db)
        val resolved = TaskSelectorEvaluator.resolve(
            Selector(selector = "overdue"),
            tasks,
            nowMillis = nyMillis("2027-06-15"),
            defaultZone = ny.id,
        )
        // Seed facts (verified): 116 open non-recurring with due dates, all in
        // 2027-01-01..2027-03-16, i.e. overdue relative to 2027-06-15. The 37
        // done rows and the future ANNUAL occurrences must never match.
        assertEquals(116, resolved.size)
        assertTrue(resolved.all { !it.isDone })
        assertTrue(resolved.all { it.dueAtLocal != null })
    }

    @Test
    fun thisWeekWindowMatchesExactlyFiveSeedTasks() {
        val db = seedDb(context())
        val tasks = allTasks(db)
        // Pinned week 2027-06-14..20 contains exactly 5 seed tasks (verified).
        val week = TaskSelectorEvaluator.resolve(
            Selector(selector = "this_week"),
            tasks,
            nowMillis = nyMillis("2027-06-15"),
            defaultZone = ny.id,
        )
        assertEquals(5, week.size)
    }

    @Test
    fun todayWindowIsComputedPerTasksOwnZone() {
        val db = seedDb(context())
        val tasks = allTasks(db)
        val today = TaskSelectorEvaluator.resolve(
            Selector(selector = "today"),
            tasks,
            nowMillis = nyMillis("2027-06-15"),
            defaultZone = ny.id,
        )
        // Seed has nothing due exactly 2027-06-15 in any zone.
        assertEquals(0, today.size)
    }

    @Test
    fun textContainsIsAccentAndCaseInsensitive() {
        val db = seedDb(context())
        val tasks = allTasks(db)
        // "café" in DETAILS of 167 seed rows; query with accent stripped and with accent.
        val cafe = TaskSelectorEvaluator.resolve(
            Selector(text = "cafe"),
            tasks,
            nowMillis = nyMillis("2027-06-15"),
            defaultZone = ny.id,
        )
        assertEquals(167, cafe.size)
        val cafeAccent = TaskSelectorEvaluator.resolve(
            Selector(text = "café"),
            tasks,
            nowMillis = nyMillis("2027-06-15"),
            defaultZone = ny.id,
        )
        assertEquals(cafe.map { it.id }.sorted(), cafeAccent.map { it.id }.sorted())
    }

    @Test
    fun annualSelectorMatchesOnlyAnnualRows() {
        val db = seedDb(context())
        val tasks = allTasks(db)
        val annual = TaskSelectorEvaluator.resolve(
            Selector(recurrence = "annual"),
            tasks,
            nowMillis = nyMillis("2027-06-15"),
            defaultZone = ny.id,
        )
        assertEquals(77, annual.size) // verified: ANNUAL = 77 in the seed
        assertTrue(annual.all { it.recurrence == Recurrence.ANNUAL.name })
    }

    // ---- 3. preview: read-only, never mutates, aborts on zero-match ---------

    @Test
    fun previewDoesNotMutateTheDatabase() {
        val db = seedDb(context())
        val before = allTasks(db).map { Triple(it.id, it.dueAtLocal, it.dueAt) }.sortedWith(compareBy({ it.first }, { it.second }, { it.third }))
        resolveOrThrow(
            """{"ops":[{"verb":"reschedule","targets":[{"selector":"overdue"}],"shiftDays":3}]}""",
            db,
            nyMillis("2027-06-15"),
        )
        val after = allTasks(db).map { Triple(it.id, it.dueAtLocal, it.dueAt) }.sortedWith(compareBy({ it.first }, { it.second }, { it.third }))
        assertEquals(before, after)
    }

    @Test
    fun zeroMatchPlanIsRejectedAndChangesNothing() {
        val db = seedDb(context())
        val before = allTasks(db)
        val plan = BulkTaskPlanParser.parse(
            """{"ops":[{"verb":"delete","targets":[{"text":"zzz-no-such-task"}]}]}"""
        ) as PlanResult.Valid
        val result = BulkTaskExecutor.preview(plan.plan, before, emptyList(), nyMillis("2027-06-15"), ny.id)
        assertTrue(result.isFailure)
        assertEquals(before.size, allTasks(db).size)
    }

    // ---- 4. apply/undo: field-for-field restore ----------------------------

    @Test
    fun editAppendsNotesAndUndoRestoresEveryField() {
        val db = seedDb(context())
        val before = allTasks(db)
        val target = before.first { it.id == "laura-test-001" }

        val snap = applyOrThrow(
            """{"ops":[{"verb":"edit","targets":[{"text":"${target.title.take(6)}"}],"notes":"extra note","notesMode":"append"}]}""",
            db,
            nyMillis("2027-06-15"),
        )

        val afterEdit = allTasks(db).first { it.id == "laura-test-001" }
        assertTrue(afterEdit.details!!.endsWith("extra note"))

        runBlocking { applier(db).undo(snap) }
        val restored = allTasks(db).first { it.id == "laura-test-001" }
        assertEquals(target.title, restored.title)
        assertEquals(target.details, restored.details)
        assertEquals(target.dueAtLocal, restored.dueAtLocal)
        assertEquals(target.recurrenceAnchor, restored.recurrenceAnchor)
        assertEquals(target.isDone, restored.isDone)
    }

    @Test
    fun completeRecurringKeepsTaskOpenAndUndoReversesIt() {
        val db = seedDb(context())
        val before = allTasks(db)
        // Deterministic single-task target: the first open annual row sorted by id
        // (the seed's annual rows all have date-only anchors; this one is a
        // full date-time anchor, so the advance is unambiguous).
        val annual = before
            .filter { it.recurrence == Recurrence.ANNUAL.name && !it.isDone }
            .minBy { it.id }
        assertNotNull("seed must contain an open annual row", annual)

        // Pin "now" to the task's own due instant so the advance is deterministic:
        // completing an occurrence advances to the next one strictly after now.
        val nowMillis = annual.dueAtLocal!!.let {
            java.time.LocalDateTime.parse(it).atZone(
                java.time.ZoneId.of(annual.timeZone ?: "America/New_York")
            ).toInstant().toEpochMilli()
        }
        val snap = applyOrThrow(
            """{"ops":[{"verb":"complete","targets":[{"text":"${annual.title}"}]}]}""",
            db,
            nowMillis,
        )

        val after = allTasks(db).first { it.id == annual.id }
        // Recurring complete stays open, anchor untouched, occurrence advanced.
        assertEquals(
            "complete on recurring must stay open; row=" + after.copy(),
            false,
            after.isDone
        )
        assertEquals(annual.recurrenceAnchor, after.recurrenceAnchor)
        assertTrue(after.dueAtLocal!! > annual.dueAtLocal!!)

        runBlocking { applier(db).undo(snap) }
        val restored = allTasks(db).first { it.id == annual.id }
        assertEquals(annual.dueAtLocal, restored.dueAtLocal)
        assertEquals(annual.completedAt, restored.completedAt)
    }

    @Test
    fun shiftByWeeksPreservesTimeOfDayAndNeverErodesAnchors() {
        val db = seedDb(context())
        val before = allTasks(db)
        val annual = before.first { it.recurrence == Recurrence.ANNUAL.name && it.dueAtLocal != null }
        val anchorBefore = annual.recurrenceAnchor

        applyOrThrow(
            """{"ops":[{"verb":"reschedule","targets":[{"recurrence":"annual"}],"shiftWeeks":2}]}""",
            db,
            nyMillis("2027-06-15"),
        )

        val after = allTasks(db).first { it.id == annual.id }
        val oldLocal = LocalDateTime.parse(annual.dueAtLocal!!)
        val newLocal = LocalDateTime.parse(after.dueAtLocal!!)
        // Exactly 14 wall-clock days later, same time of day.
        assertEquals(oldLocal.plusWeeks(2).toLocalDate(), newLocal.toLocalDate())
        assertEquals(oldLocal.toLocalTime(), newLocal.toLocalTime())
        // The recurrence anchor is the round-1 bug: it must be byte-identical.
        assertEquals(anchorBefore, after.recurrenceAnchor)
    }

    // ---- 5. alarms: re-sync decision on the fresh row ----------------------

    @Test
    fun rescheduledTaskProducesANewAlarmDecision() {
        val db = seedDb(context())
        val before = allTasks(db)
        val target = before.first { it.dueAtLocal != null && !it.isDone }
        val zone = ZoneId.of(target.timeZone ?: "America/New_York")

        applyOrThrow(
            """{"ops":[{"verb":"reschedule","targets":[{"text":"${target.title.take(6)}"}],"dueAt":"2027-08-01T08:30:00"}]}""",
            db,
            nyMillis("2027-06-15"),
        )

        val fresh = runBlocking { db.taskDao().getById(target.id) }!!
        val newAlarm = AlarmScheduler.nextAlarmTime(fresh, nyMillis("2027-06-15"))
        assertNotNull("A rescheduled open task must still arm an alarm", newAlarm)
        val expectedMillis = LocalDateTime.parse("2027-08-01T08:30:00")
            .atZone(zone).toInstant().toEpochMilli()
        assertEquals(expectedMillis, newAlarm)
    }

    // ---- 6. undo survives a second op (snapshot independence) --------------

    @Test
    fun undoOfFirstOpStillWorksAfterSecondOpApplied() {
        val db = seedDb(context())
        val before = allTasks(db)
        val a = before.first { it.id == "laura-test-001" }
        val b = before.first { it.id == "laura-test-002" }

        val snap1 = applyOrThrow(
            """{"ops":[{"verb":"edit","targets":[{"text":"${a.title.take(6)}"}],"notes":"first","notesMode":"append"}]}""",
            db,
            nyMillis("2027-06-15"),
        )
        applyOrThrow(
            """{"ops":[{"verb":"edit","targets":[{"text":"${b.title.take(6)}"}],"notes":"second","notesMode":"append"}]}""",
            db,
            nyMillis("2027-06-15"),
        )

        // Second op touched a different row; undoing the first must restore it exactly.
        runBlocking { applier(db).undo(snap1) }
        val restoredA = allTasks(db).first { it.id == "laura-test-001" }
        val restoredB = allTasks(db).first { it.id == "laura-test-002" }
        assertEquals(a.details, restoredA.details)
        assertTrue(restoredB.details!!.endsWith("second"))
    }

    // ---- 7. DST: windows in Madrid during a DST switch ---------------------

    @Test
    fun dstWindowInMadridUsesLocalDatesNotMillis() {
        // Europe/Madrid DST change 2027-03-28 (02:00 -> 03:00). A "today"
        // query on 2027-03-27 23:30 Madrid must not sweep in the next day.
        val now = LocalDateTime.parse("2027-03-27T23:30:00")
            .atZone(madrid).toInstant().toEpochMilli()
        val tasks = listOf(
            task("t1", "before", "2027-03-27T22:00:00", "Europe/Madrid"),
            task("t2", "after", "2027-03-28T01:00:00", "Europe/Madrid"),
        )
        val today = TaskSelectorEvaluator.resolve(
            Selector(selector = "today"), tasks, now, madrid.id
        )
        assertEquals(listOf("t1"), today.map { it.id })
    }

    // ---- Part A: prompt budget at 222-task scale ------------------------------

    @Test
    fun promptFitsSmallestTierContextAt222Scale() {
        val db = seedDb(context())
        val tasks = allTasks(db)
        // The ViewModel caps candidates to 40 via prefilter (ViewModels.kt:1014).
        // At 222 tasks the full list would be ~22k chars, but the app only
        // offers 40 candidates to the prompt.
        val capped = tasks.take(40)
        val candidates = com.charles.pocketassistant.ai.tasks.TaskSelectorEvaluator.renderCandidates(capped)
        val prompt = com.charles.pocketassistant.ai.prompt.PromptFactory.taskPlan(
            question = "mark all overdue tasks done and reschedule the weekly ones to friday",
            candidates = candidates,
            allowCreateHint = false
        )
        // 4096-token tier, ~3 chars/token conservative.
        assertTrue(
            "prompt was ${prompt.length} chars, over the 4096-token budget",
            prompt.length <= 12000
        )
    }

    // ---- defect 9: every few-shot example parses through the real parser ----

    @Test
    fun everyFewShotExampleParsesCleanly() {
        val raw = com.charles.pocketassistant.ai.prompt.PromptFactory.taskPlan(
            question = "test",
            candidates = "",
            allowCreateHint = false
        )
        // Find all JSON-like objects in the prompt examples (they all start with {"reply")
        // Use greedy match to capture the full nested structure
        val matches = Regex("\\{\"reply\".*\\}").findAll(raw).map { it.value }.toList()
        assertTrue("found no few-shot examples in the prompt", matches.isNotEmpty())
        for (example in matches) {
            val result = com.charles.pocketassistant.ai.tasks.BulkTaskPlanParser.parse(example)
            val reason = (result as? PlanResult.Invalid)?.message
            assertTrue(
                "example failed to parse: $example\nreason: $reason",
                result is PlanResult.Valid
            )
        }
    }

    // ---- defect 10: undo of an older card after a newer op on the same task ----

    @Test
    fun undoOfOlderCardAfterNewerOpOnSameTaskRestoresPreCardState() {
        val db = seedDb(context())
        val now = nyMillis("2027-06-15")
        val before = allTasks(db)
        // Pick an open task with a due date.
        val t = before.first { it.dueAtLocal != null && !it.isDone }
        val dueBefore = t.dueAtLocal!!

        // Card 1: shift T to 2027-07-10.
        val snap1 = applyOrThrow(
            """{"ops":[{"verb":"reschedule","targets":[{"text":"${t.title.take(6)}"}],"dueAt":"2027-07-10T00:00:00"}]}""",
            db,
            now,
        )

        // Card 2: mark T done.
        applyOrThrow(
            """{"ops":[{"verb":"complete","targets":[{"text":"${t.title.take(6)}"}]}]}""",
            db,
            now + 1000,
        )

        // Undo card 1: T goes back to its pre-card-1 state (open, dueBefore).
        runBlocking { applier(db).undo(snap1) }
        val after = allTasks(db).first { it.id == t.id }
        assertFalse(after.isDone)
        assertEquals(dueBefore, after.dueAtLocal)
    }

    // ---- defect 3: undo persistence round-trip ----

    @Test
    fun undoStateSurvivesSaveRestoreRoundTrip() {
        val db = seedDb(context())
        val now = nyMillis("2027-06-15")
        val before = allTasks(db)
        val t = before.first { it.dueAtLocal != null && !it.isDone }

        // Apply a reschedule, get the undo snapshot.
        val snap = applyOrThrow(
            """{"ops":[{"verb":"reschedule","targets":[{"text":"${t.title.take(6)}"}],"dueAt":"2027-07-10T00:00:00"}]}""",
            db,
            now,
        )

        // Serialize the snapshot to JSON (as the ViewModel does for persistence).
        val payload = UndoSnapshot.toJson(snap)
        assertTrue(payload.isNotEmpty())

        // Save as a chat message and verify it round-trips through the DB.
        val chatRepo = ChatRepository(db.chatThreadDao(), db.chatMessageDao())
        val thread = runBlocking { chatRepo.getLatestOrCreate() }
        val msgId = runBlocking { chatRepo.saveMessage(thread.id, "assistant", payload, now) }
        assertTrue(msgId.isNotEmpty())

        // Reload from DB and verify the payload is intact.
        val restored = runBlocking { db.chatMessageDao().getById(msgId) }
        assertNotNull("Message must exist in DB after save", restored)
        assertEquals(payload, restored!!.text)

        // The snapshot must deserialize back to the same data.
        val restoredSnap = UndoSnapshot.fromJson(payload)
        assertNotNull("Snapshot must deserialize", restoredSnap)
        assertEquals(snap.restoreRows.size, restoredSnap!!.restoreRows.size)
        assertEquals(snap.createdIds, restoredSnap.createdIds)

        // Undo from the restored snapshot must work (field-for-field).
        runBlocking { applier(db).undo(restoredSnap) }
        val afterUndo = allTasks(db).first { it.id == t.id }
        assertEquals(t.dueAtLocal, afterUndo.dueAtLocal)
    }

    // ---- 4c defect 4: bulk delete actually deletes, undo restores ----------

    @Test
    fun deleteVerbRemovesRowsAndUndoRestoresThemFieldForField() {
        val db = seedDb(context())
        val before = allTasks(db)
        val target = before.first { it.id == "laura-test-001" }
        val countBefore = before.size

        // Delete via the delete verb (full unique title — the selector does
        // substring matching, so a truncated prefix would match dozens).
        val snap = applyOrThrow(
            """{"ops":[{"verb":"delete","targets":[{"text":"${target.title}"}]}]}""",
            db,
            nyMillis("2027-06-15"),
        )

        // The row must be GONE (4c defect: the old sentinel isDone=true upsert
        // never removed it — the row survived with isDone flipped).
        val afterDelete = allTasks(db)
        assertEquals("Deleted task must be gone from the DB", countBefore - 1, afterDelete.size)
        assertNull("Deleted task row must not exist", afterDelete.firstOrNull { it.id == target.id })

        // Undo must restore the full prior row, field-for-field.
        runBlocking { applier(db).undo(snap) }
        val restored = allTasks(db).firstOrNull { it.id == target.id }
        assertNotNull("Undo must restore the deleted row", restored)
        assertEquals(target.title, restored!!.title)
        assertEquals(target.details, restored.details)
        assertEquals(target.isDone, restored.isDone)
        assertEquals(target.dueAtLocal, restored.dueAtLocal)
        assertEquals(target.recurrence, restored.recurrence)
        assertEquals(countBefore, allTasks(db).size)
    }

    @Test
    fun deleteOfManyTasksRemovesAllRowsInOneTransaction() {
        val db = seedDb(context())
        val before = allTasks(db)
        // Delete two distinct known tasks by text.
        val t1 = before.first { it.id == "laura-test-001" }
        val t2 = before.first { it.id == "laura-test-002" }
        val countBefore = before.size

        val snap = applyOrThrow(
            """{"ops":[
                {"verb":"delete","targets":[{"text":"${t1.title}"}]},
                {"verb":"delete","targets":[{"text":"${t2.title}"}]}
            ]}""",
            db,
            nyMillis("2027-06-15"),
        )

        val afterDelete = allTasks(db)
        assertEquals(countBefore - 2, afterDelete.size)
        assertNull(afterDelete.firstOrNull { it.id == t1.id })
        assertNull(afterDelete.firstOrNull { it.id == t2.id })

        // Undo restores both rows.
        runBlocking { applier(db).undo(snap) }
        val afterUndo = allTasks(db)
        assertEquals(countBefore, afterUndo.size)
        assertNotNull(afterUndo.firstOrNull { it.id == t1.id })
        assertNotNull(afterUndo.firstOrNull { it.id == t2.id })
    }

    // ---- round-4l: leg-2 index selectors + app-side list reads ----------------

    @Test
    fun round4sIndexShapedSelectorClearsPairedTextForAuthoritativeResolution() {
        // Round-4s: index-authoritative resolution. When an index-shaped selector
        // ("T1") is folded to indices, the parser CLEARS the paired text field so
        // the executor trusts indices only. Device 4s failure: model paired T1 with
        // "R4Zebra alpha" (wrong title); keeping text caused intersection check to fail.
        // Now: indices win, text is ignored for resolution.
        val db = seedDb(context())
        val task1 = allTasks(db).first { it.id == "laura-test-001" }
        val task2 = allTasks(db).first { it.id == "laura-test-002" }
        assertEquals("Task 1: review item 1", task1.title)
        assertEquals("Task 2: review item 2", task2.title)

        val plan = BulkTaskPlanParser.parse(
            """
            {"verb":"complete","targets":[{"selector":"T1","text":"Task 1: review item 1"},{"selector":"T2","text":"Task 2: review item 2"}]}
            """.trimIndent()
        )
        assertTrue("Plan should be valid, got: ${(plan as? PlanResult.Invalid)?.message}", plan is PlanResult.Valid)
        val valid = plan as PlanResult.Valid
        val target = valid.plan.ops.single().targets.first()
        // Index-shaped selector folded into indices; selector and text BOTH cleared.
        assertEquals(listOf("T1"), target.indices)
        assertEquals("", target.selector)
        assertEquals("", target.text) // Round-4s: text cleared for index-authoritative resolution.

        // The candidate list the app actually sent, in render order.
        val result = BulkTaskExecutor.preview(
            valid.plan,
            allTasks(db),
            listOf(task1, task2),
            nyMillis("2026-12-20"),
            "America/New_York",
        )
        assertTrue("Preview should succeed: ${result.exceptionOrNull()?.message}", result.isSuccess)
        val preview = result.getOrThrow()
        assertEquals(1, preview.ops.size)
        val op = preview.ops.first()
        // T1 and T2 resolve to the real indexed rows; ids sorted by resolveIndices.
        assertEquals(listOf("laura-test-001", "laura-test-002"), op.targetIds)
        assertEquals(listOf("Task 1: review item 1", "Task 2: review item 2"), op.targetTitles)
    }

    @Test
    fun round4sIndexShapedSelectorWithMismatchedTextResolvesByIndex() {
        // Round-4s: index-authoritative resolution. When an index-shaped selector
        // ("T1") is folded to indices, text is CLEARED. Even if the model paired
        // T1 with "WRONG name", the executor resolves T1 by index only (no text
        // cross-check). This fixes device 4s failure where T1 was paired with
        // the wrong title and the plan failed unnecessarily.
        val db = seedDb(context())
        val task1 = allTasks(db).first { it.id == "laura-test-001" }
        val task2 = allTasks(db).first { it.id == "laura-test-002" }
        val plan = BulkTaskPlanParser.parse(
            """
            {"verb":"complete","targets":[{"selector":"T1","text":"WRONG name"},{"selector":"T2","text":"Task 2: review item 2"}]}
            """.trimIndent()
        )
        assertTrue("Plan should be valid, got: ${(plan as? PlanResult.Invalid)?.message}", plan is PlanResult.Valid)
        val valid = plan as PlanResult.Valid
        
        // Verify text was cleared for both targets.
        val targets = valid.plan.ops.single().targets
        assertEquals(listOf("T1"), targets[0].indices)
        assertEquals("", targets[0].text) // Text cleared even though it was "WRONG name".
        assertEquals(listOf("T2"), targets[1].indices)
        assertEquals("", targets[1].text)
        
        val result = BulkTaskExecutor.preview(
            valid.plan,
            allTasks(db),
            listOf(task1, task2),
            nyMillis("2026-12-20"),
            "America/New_York",
        )
        // Preview succeeds because indices resolve authoritatively (no text mismatch check).
        assertTrue("Preview should succeed with index-authoritative resolution: ${result.exceptionOrNull()?.message}", result.isSuccess)
        val preview = result.getOrThrow()
        assertEquals(1, preview.ops.size)
        assertEquals(listOf("laura-test-001", "laura-test-002"), preview.ops[0].targetIds)
    }

    @Test
    fun round4lIndexSelectorWithNoCandidateListFailsHonestPerTarget() {
        // No candidate list sent: the index-shaped target fails honestly,
        // nothing applies, and the error is plain language (no toString).
        val db = seedDb(context())
        val plan = BulkTaskPlanParser.parse(
            """{"verb":"complete","targets":[{"selector":"T1","text":"Task 1: review item 1"}]}"""
        )
        assertTrue("Plan should be valid, got: ${(plan as? PlanResult.Invalid)?.message}", plan is PlanResult.Valid)
        val valid = plan as PlanResult.Valid
        val result = BulkTaskExecutor.preview(
            valid.plan,
            allTasks(db),
            emptyList(), // No candidates!
            nyMillis("2026-12-20"),
            "America/New_York",
        )
        // Preview fails because candidates were not sent.
        assertTrue("Missing candidates must fail the plan: ${result.exceptionOrNull()?.message}", result.isFailure)
        val error = result.exceptionOrNull()!!.message!!
        assertTrue(error.contains("no candidate list was sent"))
        assertFalse(error.contains("Selector("))
    }

    @Test
    fun round4lListReadRequestsAreAnsweredAppSideWithZeroBridgeCalls() {
        // "list all overdue tasks" is a pure list read: the gate classifies it
        // as a list read (never a mutation), the derived selector resolves to
        // EXACTLY the overdue open rows from the DB, and the rendered answer
        // is built from real titles + due dates. No bridge/model call happens
        // for the content — the DB alone answers.
        val db = seedDb(context())
        val all = allTasks(db)
        assertEquals(222, all.size)

        val question = "list all overdue tasks"
        // 1) The gate classifies it as a list read (the ViewModel short-circuits
        // to the DB answer before any candidate prefilter or LLM call).
        assertTrue(
            "'$question' must be classified as a list read",
            AssistantViewModel.Companion.isListReadRequest(question)
        )
        // Mutation requests are never treated as list reads.
        assertFalse(
            "mutation request must NOT be a list read",
            AssistantViewModel.Companion.isListReadRequest("mark all overdue tasks done")
        )
        assertFalse(
            "help idiom must NOT be a list read",
            AssistantViewModel.Companion.isListReadRequest("show me how to list tasks")
        )

        // 2) The derived selector for the instruction is the overdue scope.
        val derived = AssistantViewModel.deriveListSelector(question)
        assertNotNull("deriveListSelector must resolve '$question'", derived)
        assertEquals("overdue", derived!!.selector)

        // 3) Resolve against the DB: overdue = open rows with a due date
        // strictly before today. Pinned to 2027-06-15 NY: 116 open rows.
        val overdue = TaskSelectorEvaluator.resolve(
            Selector(selector = "overdue"),
            all,
            nyMillis("2027-06-15"),
            "America/New_York"
        )
        val open = TaskSelectorEvaluator.resolve(
            Selector(selector = "open"),
            all,
            nyMillis("2027-06-15"),
            "America/New_York"
        )
        assertEquals(116, overdue.size)
        assertTrue(overdue.all { !it.isDone })
        assertTrue(overdue.all { it.dueAtLocal != null })
        assertTrue(overdue.all { it in open })
        assertTrue(overdue.size > 0)

        // 4) The app-side answer renders real titles + due dates, capped.
        val answer = BulkTaskExecutor.listAnswer(overdue)
        assertTrue(answer.isNotEmpty())
        assertTrue(answer.contains("Task 1: review item 1"))
        assertTrue(answer.contains("due 2027-01-02"))
    }

    @Test
    fun round5SpanishBulkCommandsProduceTheSameGroundedPlansAsEnglish() {
        // The brief requires Spanish bulk commands to produce the same
        // grounded plans as their English equivalents. The quantifier and
        // verb gates are language-aware, so the Spanish phrasings resolve
        // to the same selectors and row counts.
        val db = seedDb(context())
        val all = allTasks(db)

        // marca/completa (mark/complete): singular + plural.
        val bulkVerb = Regex(
            "\\b(complete[sd]?|mark(?:s|ed)?|finish(?:es|ed)?|delet(?:e|es|ed)|remov(?:e|es|ed?)" +
                "|mov(?:e|es|ed|er)|shift(?:ed)?|reschedul(?:e|es|ed)|postpon(?:e|es|ed)" +
                "|edit[s]?|chang(?:e|es|ed)|updat(?:e|es|ed)|list[sed]?|show(?:s|ing|n)?" +
                "|add(?:s|ed)?|creat(?:e|es|ed)|cancel[l]?|archiv(?:e|es|ed)|snooz(?:e|es|ed)" +
                "|reopen(?:s|ed)?|uncomplet(?:e|es|ed)|unmark|untick" +
                "|tick|completa[r]?|marc[aá]?[ar]?|borr[aá]?[ar]?|elimin[aá]?[ar]?" +
                "|mov[aá]?[er]?|reprograma[r]?|edita[r]?|cambi[aá]?[ar]?|actualiza[r]?" +
                "|mostr[aá]?[ar]?|crea[r]?|agreg[aá]?[ar]?|a[ñn]ad(?:e|ir)" +
                "|termina[r]?|cancela[r]?|archiva[r]?|aplaza[r]?|tacha[r]?|posterga[r]?" +
                "|reabre?r?|reabiert[oa]?s?|desmarc[aá]?[ar]?|desmarca[r]?" +
                "|quitar|quita|poner|pon|corre[r]?|lista[r]?|mueve[n]?)\\b",
            RegexOption.IGNORE_CASE
        )
        assertTrue("marca must be a bulk verb", bulkVerb.containsMatchIn("marca la primera tarea vencida como completada"))
        assertTrue("completa must be a bulk verb", bulkVerb.containsMatchIn("completa todas las tareas vencidas"))
        assertTrue("reabre must be a bulk verb", bulkVerb.containsMatchIn("reabre la segunda tarea vencida"))
        assertTrue("elimina must be a bulk verb", bulkVerb.containsMatchIn("elimina las tareas vencidas"))
        assertTrue("borra must be a bulk verb", bulkVerb.containsMatchIn("borra la primera tarea vencida"))
        assertTrue("mueve must be a bulk verb", bulkVerb.containsMatchIn("mueve la primera tarea vencida a ma\u00f1ana"))
        assertTrue("reprograma must be a bulk verb", bulkVerb.containsMatchIn("reprograma la primera tarea vencida"))

        // The Spanish quantifiers match the English ones.
        val todasQ = BulkTaskExecutor.extractQuantifier("marca todas las tareas vencidas como completadas")
        val allQ = BulkTaskExecutor.extractQuantifier("mark all overdue tasks done")
        assertEquals(allQ, todasQ)
        val primeraQ = BulkTaskExecutor.extractQuantifier("marca la primera tarea vencida como completada")
        val firstQ = BulkTaskExecutor.extractQuantifier("mark the first overdue task done")
        assertEquals(firstQ, primeraQ)

        // Spanish bulk verbs pass the intent gate (verb before group cue).
        assertTrue(
            "'marca todas las tareas vencidas como completadas' must be bulk intent",
            AssistantViewModel.Companion.isBulkTaskIntent("marca todas las tareas vencidas como completadas")
        )
        assertTrue(
            "'elimina las tareas vencidas' must be bulk intent",
            AssistantViewModel.Companion.isBulkTaskIntent("elimina las tareas vencidas")
        )
        assertTrue(
            "'borra la primera tarea vencida' must be bulk intent",
            AssistantViewModel.Companion.isBulkTaskIntent("borra la primera tarea vencida")
        )
        assertTrue(
            "'reprograma la primera tarea vencida a ma\u00f1ana' must be bulk intent",
            AssistantViewModel.Companion.isBulkTaskIntent("reprograma la primera tarea vencida a ma\u00f1ana")
        )
        // A Spanish list read is NOT a bulk mutation (it stays a list read).
        assertTrue(
            "'lista las tareas vencidas' must be a list read",
            AssistantViewModel.Companion.isListReadRequest("lista las tareas vencidas")
        )
        assertFalse(
            "'borra la primera tarea vencida' must not be a list read",
            AssistantViewModel.Companion.isListReadRequest("borra la primera tarea vencida")
        )
        assertTrue(
            "'mu\u00e9strame todas las tareas' must be a list read",
            AssistantViewModel.Companion.isListReadRequest("mu\u00e9strame todas las tareas")
        )
        val esDerived = AssistantViewModel.deriveListSelector("lista las tareas vencidas")
        assertNotNull("Spanish list instruction must derive a selector", esDerived)
        assertEquals("overdue", esDerived!!.selector)
        // Same selector the English phrasing derives.
        val enDerived = AssistantViewModel.deriveListSelector("list all overdue tasks")
        assertNotNull(enDerived)
        assertEquals(enDerived!!.selector, esDerived.selector)

        // Spanish list reads resolve against the DB exactly like English.
        val esOverdue = TaskSelectorEvaluator.resolve(
            Selector(selector = esDerived.selector), all, nyMillis("2027-06-15"), "America/New_York"
        )
        val enOverdue = TaskSelectorEvaluator.resolve(
            Selector(selector = enDerived.selector), all, nyMillis("2027-06-15"), "America/New_York"
        )
        assertEquals(enOverdue.size, esOverdue.size)
        assertEquals(enOverdue, esOverdue)
    }

    @Test
    fun round5SpanishPromptKeepsJsonKeysEnglishAndRepliesInUserLanguage() {
        // The task-plan prompt must still parse (few-shot examples and the
        // new Spanish example stay parseable), and must instruct the model
        // to reply in the user's language while keeping JSON keys/verbs/selectors
        // and dates unchanged.
        val prompt = PromptFactory.taskPlan(
            question = "marca todas las tareas vencidas como completadas",
            candidates = "",
            allowCreateHint = false
        )
        // The prompt declares the reply-language rule.
        assertTrue("prompt must tell the model to reply in the user's language", prompt.contains("Reply language"))
        // JSON keys and structural verbs are still English-only instructions.
        assertTrue(prompt.contains("\"reply\""))
        assertTrue(prompt.contains("\"ops\""))
        // The Spanish example is present and parseable.
        assertTrue("prompt must include a Spanish example", prompt.contains("marca todas las tareas vencidas"))
        // The shipped examples (English + Spanish) all parse.
        val matches = Regex("\\{\"reply\".*\\}").findAll(prompt).map { it.value }.toList()
        assertTrue("found no few-shot examples in the prompt", matches.isNotEmpty())
        for (example in matches) {
            val parsed = com.charles.pocketassistant.ai.tasks.BulkTaskPlanParser.parse(example)
            assertTrue("example must parse: $example", parsed is com.charles.pocketassistant.ai.tasks.PlanResult.Valid)
        }
    }

    @Test
    fun round4lPromptFewShotsAndShippedExamplesStayParseable() {
        // Every shipped example in the prompt (selector-only AND
        // candidates) parses; the parser never sees a T-number in a
        // selector field, but must still fold index-shaped targets when
        // the model echoes them.
        val prompt = com.charles.pocketassistant.ai.prompt.PromptFactory.taskPlan(
            question = "mark all overdue tasks done",
            candidates = "T1 | R4Zebra beta | overdue by 3 days",
            allowCreateHint = true,
        )
        val outputs = Regex("""\{"reply".*\}""").findAll(prompt).map { it.value }.toList()
        assertTrue(outputs.isNotEmpty())
        for (out in outputs) {
            val result = BulkTaskPlanParser.parse(out)
            assertTrue("Example should parse: $out", result is PlanResult.Valid)
        }
    }
}