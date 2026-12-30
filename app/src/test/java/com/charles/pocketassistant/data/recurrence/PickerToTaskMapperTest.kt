package com.charles.pocketassistant.data.recurrence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * Round-2c DEFECT 1 tests: PickerToTaskMapper pure function.
 *
 * Verifies:
 * - Picked future date+time survives exactly (seconds = 0)
 * - Feb 29 2028 annual keeps Feb 29 as anchor
 * - NONE recurrence keeps picked date (no anchor needed)
 * - Zone is passed through correctly
 */
class PickerToTaskMapperTest {

    private val nyZone = ZoneId.of("America/New_York")
    private val madridZone = ZoneId.of("Europe/Madrid")

    @Test
    fun `picked future date and time survive exactly with seconds zero`() {
        val date = LocalDate.of(2026, 12, 25)
        val hour = 14
        val minute = 30

        val result = PickerToTaskMapper.mapToTaskFields(
            selectedDate = date,
            selectedHour = hour,
            selectedMinute = minute,
            recurrence = Recurrence.NONE,
            feb29Policy = null,
            timeZone = nyZone
        )

        assertNotNull(result.dueAtLocal)
        assertEquals("2026-12-25T14:30:00", result.dueAtLocal)
        assertEquals("America/New_York", result.timeZone)
        assertEquals(Recurrence.NONE, result.recurrence)
        // Anchor is also set (same as due date) for consistency
        assertEquals("2026-12-25T14:30:00", result.recurrenceAnchor)
    }

    @Test
    fun `feb29 2028 annual keeps feb29 as anchor`() {
        val date = LocalDate.of(2028, 2, 29)
        val hour = 9
        val minute = 0

        val result = PickerToTaskMapper.mapToTaskFields(
            selectedDate = date,
            selectedHour = hour,
            selectedMinute = minute,
            recurrence = Recurrence.ANNUAL,
            feb29Policy = Feb29Policy.FEB_28,
            timeZone = madridZone
        )

        assertNotNull(result.dueAtLocal)
        assertEquals("2028-02-29T09:00:00", result.dueAtLocal)
        assertEquals("2028-02-29T09:00:00", result.recurrenceAnchor)
        assertEquals(Feb29Policy.FEB_28, result.feb29Policy)
        assertEquals(Recurrence.ANNUAL, result.recurrence)
    }

    @Test
    fun `none recurrence keeps picked date with anchor set`() {
        val date = LocalDate.of(2026, 12, 18)
        val hour = 16
        val minute = 45

        val result = PickerToTaskMapper.mapToTaskFields(
            selectedDate = date,
            selectedHour = hour,
            selectedMinute = minute,
            recurrence = Recurrence.NONE,
            feb29Policy = null,
            timeZone = nyZone
        )

        assertEquals("2026-12-18T16:45:00", result.dueAtLocal)
        // Anchor is set even for NONE recurrence (consistency)
        assertEquals("2026-12-18T16:45:00", result.recurrenceAnchor)
        assertEquals(Recurrence.NONE, result.recurrence)
    }

    @Test
    fun `zone is passed through correctly`() {
        val date = LocalDate.of(2027, 6, 15)
        val hour = 12
        val minute = 0

        val resultNyc = PickerToTaskMapper.mapToTaskFields(
            selectedDate = date,
            selectedHour = hour,
            selectedMinute = minute,
            recurrence = Recurrence.MONTHLY,
            feb29Policy = null,
            timeZone = nyZone
        )

        assertEquals("America/New_York", resultNyc.timeZone)
        assertEquals("2027-06-15T12:00:00", resultNyc.dueAtLocal)

        val resultMadrid = PickerToTaskMapper.mapToTaskFields(
            selectedDate = date,
            selectedHour = hour,
            selectedMinute = minute,
            recurrence = Recurrence.MONTHLY,
            feb29Policy = null,
            timeZone = madridZone
        )

        assertEquals("Europe/Madrid", resultMadrid.timeZone)
        assertEquals("2027-06-15T12:00:00", resultMadrid.dueAtLocal)
    }

    @Test
    fun `null timeZone passes through as null`() {
        val date = LocalDate.of(2026, 12, 25)
        val hour = 10
        val minute = 0

        val result = PickerToTaskMapper.mapToTaskFields(
            selectedDate = date,
            selectedHour = hour,
            selectedMinute = minute,
            recurrence = Recurrence.NONE,
            feb29Policy = null,
            timeZone = null
        )

        assertNull(result.timeZone)
        assertEquals("2026-12-25T10:00:00", result.dueAtLocal)
    }

    @Test
    fun `null selectedDate returns null dueAtLocal`() {
        val result = PickerToTaskMapper.mapToTaskFields(
            selectedDate = null,
            selectedHour = 12,
            selectedMinute = 0,
            recurrence = Recurrence.NONE,
            feb29Policy = null,
            timeZone = nyZone
        )

        assertNull(result.dueAtLocal)
        assertNull(result.recurrenceAnchor)
        assertEquals("America/New_York", result.timeZone)
    }

    @Test
    fun `requiresFeb29Policy returns true for annual feb29 date`() {
        val feb29Date = LocalDate.of(2028, 2, 29)
        org.junit.Assert.assertTrue(
            PickerToTaskMapper.requiresFeb29Policy(feb29Date, Recurrence.ANNUAL)
        )
    }

    @Test
    fun `requiresFeb29Policy returns false for non-annual or non-feb29`() {
        val feb29Date = LocalDate.of(2028, 2, 29)
        val regularDate = LocalDate.of(2026, 12, 25)

        // Annual but not Feb 29
        org.junit.Assert.assertFalse(
            PickerToTaskMapper.requiresFeb29Policy(regularDate, Recurrence.ANNUAL)
        )
        // Not annual
        org.junit.Assert.assertFalse(
            PickerToTaskMapper.requiresFeb29Policy(feb29Date, Recurrence.NONE)
        )
        org.junit.Assert.assertFalse(
            PickerToTaskMapper.requiresFeb29Policy(feb29Date, Recurrence.WEEKLY)
        )
        org.junit.Assert.assertFalse(
            PickerToTaskMapper.requiresFeb29Policy(feb29Date, Recurrence.MONTHLY)
        )
    }

    @Test
    fun `requiresFeb29Policy returns false for null date`() {
        org.junit.Assert.assertFalse(
            PickerToTaskMapper.requiresFeb29Policy(null, Recurrence.ANNUAL)
        )
    }

    @Test
    fun `feb29 policies are preserved through mapping`() {
        val feb29Date = LocalDate.of(2028, 2, 29)

        for (policy in Feb29Policy.entries) {
            val result = PickerToTaskMapper.mapToTaskFields(
                selectedDate = feb29Date,
                selectedHour = 12,
                selectedMinute = 0,
                recurrence = Recurrence.ANNUAL,
                feb29Policy = policy,
                timeZone = nyZone
            )
            assertEquals(policy, result.feb29Policy)
        }
    }
}
