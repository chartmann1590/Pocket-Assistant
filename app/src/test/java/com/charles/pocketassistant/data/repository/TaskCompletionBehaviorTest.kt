package com.charles.pocketassistant.data.repository

import com.charles.pocketassistant.data.db.TaskSchemaSql
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager

/**
 * Round-2 completion-behavior tests.
 *
 * Verifies the fixed completion semantics against the real schema and
 * the real [RecurrenceEngine]:
 * - completing a recurring task keeps it visible and advances it from
 *   `recurrenceAnchor` (not from the mutated dueAtLocal),
 * - the Feb-29 anchor survives any number of completions,
 * - the monthly Jan-31 anchor survives clamped months (Feb, Apr, Jun),
 * - completing a one-off task hides it (isDone=true).
 *
 * Completion instants are computed with [RecurrenceEngine.localStringToMillis]
 * so wall-clock expectations stay in one place.
 */
class TaskCompletionBehaviorTest {

    /** Millis for an ISO-8601 local wall time in [zone], via the engine itself. */
    private fun millisOf(local: String, zone: String = "America/New_York"): Long =
        RecurrenceEngine.localStringToMillis(local, zone)!!

    private fun openConn(): java.sql.Connection {
        val conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        conn.createStatement().use { it.execute(TaskSchemaSql.CREATE_TASKS_V3) }
        conn.createStatement().use { it.execute(TaskSchemaSql.ALTER_TASKS_V3_TO_V4) }
        conn.createStatement().use { it.execute(TaskSchemaSql.BACKFILL_RECURRENCE_ANCHOR_V3_TO_V4) }
        return conn
    }

    /** Insert a v3-shaped task and migrate to v4 (anchor = dueAtLocal for recurring). */
    private fun insertTask(
        conn: java.sql.Connection,
        id: String,
        title: String,
        dueAtLocal: String,
        recurrence: Recurrence?,
        feb29Policy: Feb29Policy? = null
    ) {
        val recurrenceValue = recurrence?.name
        val policyValue = feb29Policy?.name ?: ""
        val dueAtMillis = recurrenceValue?.let { millisOf(dueAtLocal) }
        val createdAt = System.currentTimeMillis()
        // recurrenceAnchor is set explicitly (mirrors the migration backfill) so
        // the anchor does not drift with dueAtLocal across completions.
        val anchorValue = if (recurrenceValue != null) dueAtLocal else null
        conn.prepareStatement(
            "INSERT INTO tasks (id, title, dueAt, isDone, createdAt, recurrence, " +
                "timeZone, dueAtLocal, feb29Policy, updatedAt, completedAt, recurrenceAnchor) " +
                "VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, NULL, ?)"
        ).use { ps ->
            ps.setString(1, id)
            ps.setString(2, title)
            if (dueAtMillis == null) ps.setNull(3, java.sql.Types.INTEGER) else ps.setLong(3, dueAtMillis)
            ps.setLong(4, createdAt)
            ps.setString(5, recurrenceValue ?: "NONE")
            ps.setString(6, "America/New_York")
            ps.setString(7, dueAtLocal)
            ps.setString(8, policyValue)
            ps.setLong(9, createdAt)
            if (anchorValue == null) ps.setNull(10, java.sql.Types.VARCHAR) else ps.setString(10, anchorValue)
            ps.executeUpdate()
        }
    }

    private fun queryRow(conn: java.sql.Connection, id: String): Map<String, Any?> {
        conn.createStatement().use { st ->
            st.executeQuery("SELECT * FROM tasks WHERE id='$id'").use { rs ->
                if (!rs.next()) return emptyMap()
                val map = mutableMapOf<String, Any?>()
                val meta = rs.metaData
                for (i in 1..meta.columnCount) {
                    map[meta.getColumnName(i)] = when (val obj = rs.getObject(i)) {
                        null -> null
                        is Int -> obj
                        is Long -> obj
                        is String -> obj
                        else -> obj.toString()
                    }
                }
                return map
            }
        }
    }

    /**
     * Mirrors TaskRepository.setDone for the recurring path: advance from
     * `recurrenceAnchor ?: dueAtLocal` using the completion instant, keep
     * the row open (isDone=0), leave the anchor untouched, set completedAt.
     * Returns the new dueAtLocal.
     */
    private fun completeRecurring(
        conn: java.sql.Connection,
        id: String,
        completedAtMillis: Long
    ): String? {
        val row = queryRow(conn, id)
        val recurrence = Recurrence.fromName(row["recurrence"] as? String)
        val anchor = (row["recurrenceAnchor"] as? String) ?: (row["dueAtLocal"] as? String)
        val policy = Feb29Policy.fromName(row["feb29Policy"] as? String)
        val next = RecurrenceEngine.advanceAfterCompletion(
            recurrence = recurrence,
            dueAtLocal = anchor,
            timeZone = row["timeZone"] as? String,
            completedAtMillis = completedAtMillis,
            feb29Policy = policy
        )
        if (next == null) {
            // No further occurrence (e.g. SKIP policy past the last leap year):
            // the repo marks the task done and keeps the current due date.
            conn.prepareStatement(
                "UPDATE tasks SET isDone = 1, updatedAt = ?, completedAt = ? WHERE id = ?"
            ).use { ps ->
                ps.setLong(1, completedAtMillis)
                ps.setLong(2, completedAtMillis)
                ps.setString(3, id)
                ps.executeUpdate()
            }
            return null
        }
        val nextLocal = RecurrenceEngine.millisToLocalString(next, row["timeZone"] as? String)
        conn.prepareStatement(
            "UPDATE tasks SET isDone = 0, dueAt = ?, dueAtLocal = ?, " +
                "updatedAt = ?, completedAt = ? WHERE id = ?"
        ).use { ps ->
            ps.setLong(1, next)
            ps.setString(2, nextLocal)
            ps.setLong(3, completedAtMillis)
            ps.setLong(4, completedAtMillis)
            ps.setString(5, id)
            ps.executeUpdate()
        }
        return nextLocal
    }

    /** Complete a one-off task the way the repo does: hide it, keep its due date. */
    private fun completeOneOff(conn: java.sql.Connection, id: String, atMillis: Long) {
        conn.prepareStatement(
            "UPDATE tasks SET isDone = 1, updatedAt = ?, completedAt = ? WHERE id = ?"
        ).use { ps ->
            ps.setLong(1, atMillis)
            ps.setLong(2, atMillis)
            ps.setString(3, id)
            ps.executeUpdate()
        }
    }

    /** The set of dueAtLocal values the task shows up in a [from, until] window. */
    private fun dueDatesInWindow(conn: java.sql.Connection, id: String, from: String, until: String): List<String> {
        conn.createStatement().use { st ->
            st.executeQuery(
                "SELECT dueAtLocal FROM tasks WHERE id='$id' AND isDone=0 " +
                    "AND dueAtLocal >= '$from' AND dueAtLocal <= '$until' ORDER BY dueAtLocal"
            ).use { rs ->
                val out = mutableListOf<String>()
                while (rs.next()) out.add(rs.getString(1))
                return out
            }
        }
    }

    // ---------- Feb-29 annual: anchor must survive completions ----------

    @Test
    fun `feb29 feb28 policy anchor survives four completions`() {
        val conn = openConn()
        insertTask(
            conn, "feb29-a", "Leap day", "2028-02-29T09:00:00",
            Recurrence.ANNUAL, Feb29Policy.FEB_28
        )

        // Completion instants: one hour after each occurrence's wall time.
        val completions = listOf(
            millisOf("2028-02-29T10:00:00"),
            millisOf("2029-02-28T10:00:00"),
            millisOf("2030-02-28T10:00:00"),
            millisOf("2031-02-28T10:00:00"),
            millisOf("2032-02-29T10:00:00")
        )
        val expected = listOf(
            "2029-02-28T09:00:00",
            "2030-02-28T09:00:00",
            "2031-02-28T09:00:00",
            "2032-02-29T09:00:00",
            // Anchor is the fixed 2028-02-29: after the 2032-02-29 occurrence the
            // next resolution is 2033-02-28 (FEB_28 in the next non-leap year).
            "2033-02-28T09:00:00"
        )
        completions.forEachIndexed { i, at ->
            val actual = completeRecurring(conn, "feb29-a", at)
            assertEquals("completion $i", expected[i], actual)
        }

        // Anchor untouched, task stays open, dueAtLocal now the last next occurrence.
        val row = queryRow(conn, "feb29-a")
        assertEquals("2028-02-29T09:00:00", row["recurrenceAnchor"])
        assertEquals(0, row["isDone"])
        assertEquals("2033-02-28T09:00:00", row["dueAtLocal"])
        assertFalse(row["completedAt"] == null)
        conn.close()
    }

    @Test
    fun `feb29 mar1 policy anchor survives four completions`() {
        val conn = openConn()
        insertTask(
            conn, "feb29-m", "Leap day mar1", "2028-02-29T09:00:00",
            Recurrence.ANNUAL, Feb29Policy.MAR_1
        )

        val completions = listOf(
            millisOf("2028-02-29T10:00:00"),
            millisOf("2029-03-01T10:00:00"),
            millisOf("2030-03-01T10:00:00"),
            millisOf("2031-03-01T10:00:00"),
            // 2032 is a leap year: MAR_1 only applies in non-leap years, so the
            // occurrence is 2032-02-29 and we complete it one hour later.
            millisOf("2032-02-29T10:00:00")
        )
        val expected = listOf(
            "2029-03-01T09:00:00",
            "2030-03-01T09:00:00",
            "2031-03-01T09:00:00",
            "2032-02-29T09:00:00",
            // After the 2032-02-29 occurrence the next non-leap resolution is
            // 2033-03-01 (MAR_1 policy).
            "2033-03-01T09:00:00"
        )
        completions.forEachIndexed { i, at ->
            assertEquals("completion $i", expected[i], completeRecurring(conn, "feb29-m", at))
        }

        val row = queryRow(conn, "feb29-m")
        assertEquals("2028-02-29T09:00:00", row["recurrenceAnchor"])
        assertEquals(0, row["isDone"])
        assertEquals("2033-03-01T09:00:00", row["dueAtLocal"])
        conn.close()
    }

    @Test
    fun `feb29 skip policy anchor survives completions`() {
        val conn = openConn()
        insertTask(
            conn, "feb29-s", "Leap day skip", "2028-02-29T09:00:00",
            Recurrence.ANNUAL, Feb29Policy.SKIP
        )

        // SKIP: 2029/2030/2031 have no Feb 29. Completing the 2032-02-29
        // occurrence (one hour after its 09:00 wall time) makes the next
        // strictly-later occurrence 2036-02-29.
        val s1 = completeRecurring(conn, "feb29-s", millisOf("2032-02-29T10:00:00"))
        assertEquals("2036-02-29T09:00:00", s1)
        // Completing the 2036 occurrence advances to the next leap year, 2040.
        val s2 = completeRecurring(conn, "feb29-s", millisOf("2036-02-29T10:00:00"))
        assertEquals("2040-02-29T09:00:00", s2)

        val row = queryRow(conn, "feb29-s")
        assertEquals("2028-02-29T09:00:00", row["recurrenceAnchor"])
        assertEquals(0, row["isDone"])
        conn.close()
    }

    @Test
    fun `feb29 without policy defaults to feb28`() {
        val conn = openConn()
        // Empty feb29Policy on a v3 row: the engine treats null as FEB_28.
        insertTask(
            conn, "feb29-d", "Leap day default", "2028-02-29T09:00:00",
            Recurrence.ANNUAL, null
        )
        assertEquals(
            "2029-02-28T09:00:00",
            completeRecurring(conn, "feb29-d", millisOf("2028-02-29T10:00:00"))
        )
        conn.close()
    }

    // ---------- Monthly: clamped months must not erode the anchor ----------

    @Test
    fun `monthly jan31 anchor survives clamped months`() {
        val conn = openConn()
        insertTask(
            conn, "monthly", "Monthly bills", "2026-01-31T09:00:00",
            Recurrence.MONTHLY
        )

        // Complete Jan 31 -> Feb 28 (clamped). Complete Feb 28 -> Mar 31.
        // Complete Mar 31 -> Apr 30. Complete Apr 30 -> May 31.
        assertEquals("2026-02-28T09:00:00", completeRecurring(conn, "monthly", millisOf("2026-01-31T10:00:00")))
        assertEquals("2026-03-31T09:00:00", completeRecurring(conn, "monthly", millisOf("2026-02-28T10:00:00")))
        assertEquals("2026-04-30T09:00:00", completeRecurring(conn, "monthly", millisOf("2026-03-31T10:00:00")))
        assertEquals("2026-05-31T09:00:00", completeRecurring(conn, "monthly", millisOf("2026-04-30T10:00:00")))

        val row = queryRow(conn, "monthly")
        assertEquals("2026-01-31T09:00:00", row["recurrenceAnchor"])
        assertEquals(0, row["isDone"])
        assertEquals("2026-05-31T09:00:00", row["dueAtLocal"])
        conn.close()
    }

    @Test
    fun `monthly jan31 in leap year clamps to feb29`() {
        val conn = openConn()
        insertTask(
            conn, "monthly-leap", "Monthly bills leap", "2028-01-31T09:00:00",
            Recurrence.MONTHLY
        )
        // 2028 is a leap year: Jan 31 -> Feb 29 (not Feb 28).
        assertEquals("2028-02-29T09:00:00", completeRecurring(conn, "monthly-leap", millisOf("2028-01-31T10:00:00")))
        conn.close()
    }

    // ---------- Weekly ----------

    @Test
    fun `weekly completion chains correctly`() {
        val conn = openConn()
        insertTask(
            conn, "weekly", "Weekly sync", "2026-07-10T09:00:00",
            Recurrence.WEEKLY
        )

        // Each occurrence is completed one hour after its wall time; the
        // completion instant chains forward (previous occurrence + 1h).
        val expected = listOf(
            "2026-07-17T09:00:00",
            "2026-07-24T09:00:00",
            "2026-07-31T09:00:00",
            "2026-08-07T09:00:00",
            "2026-08-14T09:00:00",
            "2026-08-21T09:00:00",
            "2026-08-28T09:00:00",
            "2026-09-04T09:00:00",
            "2026-09-11T09:00:00",
            "2026-09-18T09:00:00"
        )
        expected.forEachIndexed { i, next ->
            // Complete the occurrence that is due now (one week before `next`).
            val occurrence = expected.getOrNull(i - 1) ?: "2026-07-10T09:00:00"
            val at = millisOf(occurrence.replace("09:00:00", "10:00:00"))
            assertEquals("completion $i", next, completeRecurring(conn, "weekly", at))
        }

        val row = queryRow(conn, "weekly")
        assertEquals("2026-07-10T09:00:00", row["recurrenceAnchor"])
        assertEquals(0, row["isDone"])
        assertEquals("2026-09-18T09:00:00", row["dueAtLocal"])
        conn.close()
    }

    // ---------- One-off tasks ----------

    @Test
    fun `one-off completion hides the task`() {
        val conn = openConn()
        insertTask(conn, "oneoff", "Buy milk", "2026-12-18T09:00:00", null)

        completeOneOff(conn, "oneoff", millisOf("2026-12-18T10:00:00"))

        val row = queryRow(conn, "oneoff")
        assertEquals(1, row["isDone"])
        assertEquals("2026-12-18T09:00:00", row["dueAtLocal"]) // unchanged
        assertFalse(row["completedAt"] == null)
        // Hidden from the open-task windows.
        assertTrue(dueDatesInWindow(conn, "oneoff", "2026-01-01T00:00:00", "2027-01-01T00:00:00").isEmpty())
        conn.close()
    }

    @Test
    fun `one-off with no due date can still be completed`() {
        val conn = openConn()
        // sqlite-jdbc miscounts placeholders when NULL literals sit between bound
        // params, so use a plain statement with inline literals (test-only data).
        val now = System.currentTimeMillis()
        conn.createStatement().use { st ->
            st.executeUpdate(
                "INSERT INTO tasks (id, title, dueAt, isDone, createdAt, recurrence, " +
                    "timeZone, dueAtLocal, feb29Policy, updatedAt, completedAt) VALUES " +
                    "('nodate', 'Someday task', NULL, 0, $now, 'NONE', " +
                    "'America/New_York', NULL, '', $now, NULL)"
            )
        }

        completeOneOff(conn, "nodate", System.currentTimeMillis())

        val row = queryRow(conn, "nodate")
        assertEquals(1, row["isDone"])
        assertNull(row["dueAtLocal"])
        assertFalse(row["completedAt"] == null)
        conn.close()
    }

    // ---------- Window visibility after completions ----------

    @Test
    fun `completed recurring task stays visible in its new window`() {
        val conn = openConn()
        insertTask(
            conn, "visible", "Visible task", "2026-07-10T09:00:00",
            Recurrence.WEEKLY
        )
        // Complete the 2026-07-10 occurrence -> next is 2026-07-17.
        completeRecurring(conn, "visible", millisOf("2026-07-10T10:00:00"))

        // Old window: the task is gone from it.
        assertTrue(
            dueDatesInWindow(conn, "visible", "2026-07-06T00:00:00", "2026-07-12T00:00:00").isEmpty()
        )
        // New window: the task appears at its next occurrence.
        assertEquals(
            listOf("2026-07-17T09:00:00"),
            dueDatesInWindow(conn, "visible", "2026-07-13T00:00:00", "2026-07-19T00:00:00")
        )
        conn.close()
    }

    @Test
    fun `repeated completion keeps task in exactly one future window`() {
        val conn = openConn()
        insertTask(
            conn, "chained", "Chained task", "2026-07-10T09:00:00",
            Recurrence.WEEKLY
        )
        // Complete three occurrences in a row, each one hour after its wall time.
        completeRecurring(conn, "chained", millisOf("2026-07-10T10:00:00"))
        completeRecurring(conn, "chained", millisOf("2026-07-17T10:00:00"))
        completeRecurring(conn, "chained", millisOf("2026-07-24T10:00:00"))

        // Only the final occurrence (2026-07-31) is open; earlier windows empty.
        assertTrue(dueDatesInWindow(conn, "chained", "2026-07-06T00:00:00", "2026-07-12T00:00:00").isEmpty())
        assertTrue(dueDatesInWindow(conn, "chained", "2026-07-13T00:00:00", "2026-07-19T00:00:00").isEmpty())
        assertTrue(dueDatesInWindow(conn, "chained", "2026-07-20T00:00:00", "2026-07-26T00:00:00").isEmpty())
        assertEquals(
            listOf("2026-07-31T09:00:00"),
            dueDatesInWindow(conn, "chained", "2026-07-27T00:00:00", "2026-08-02T00:00:00")
        )
        conn.close()
    }
}