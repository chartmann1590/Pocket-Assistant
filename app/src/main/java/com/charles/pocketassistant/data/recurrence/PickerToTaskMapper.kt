package com.charles.pocketassistant.data.recurrence

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Result of mapping picker UI selections to task entity fields.
 * All fields are strings in the format expected by TaskEntity.
 */
data class PickerMappedTaskFields(
    val dueAtLocal: String?,
    val recurrenceAnchor: String?,
    val timeZone: String?,
    val recurrence: Recurrence,
    val feb29Policy: Feb29Policy?
)

/**
 * Pure function that maps picker UI selections to task entity fields.
 * 
 * This function exists to ensure that date/time picker selections are correctly
 * translated to the task's dueAtLocal, recurrenceAnchor, and timeZone fields.
 * 
 * Key behaviors:
 * - Selected future date+time survives exactly (seconds are 0)
 * - Feb 29 2028 annual keeps Feb 29 as anchor
 * - NONE recurrence keeps picked date (no anchor transformation)
 * - Zone is passed through unchanged
 */
object PickerToTaskMapper {
    
    private val LOCAL_SECONDS_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")
    
    /**
     * Map picker selections to task fields.
     * 
     * @param selectedDate The date selected in the date picker (null if not selected)
     * @param selectedHour The hour selected (0-23)
     * @param selectedMinute The minute selected (0-59)
     * @param recurrence The recurrence pattern selected
     * @param feb29Policy The Feb-29 policy (only relevant for ANNUAL with Feb 29 anchor)
     * @param timeZone The IANA timezone ID (null means device default)
     * @return PickerMappedTaskFields with the mapped values
     */
    fun mapToTaskFields(
        selectedDate: LocalDate?,
        selectedHour: Int,
        selectedMinute: Int,
        recurrence: Recurrence,
        feb29Policy: Feb29Policy?,
        timeZone: ZoneId?
    ): PickerMappedTaskFields {
        // If no date selected, return nulls (task without due date)
        if (selectedDate == null) {
            return PickerMappedTaskFields(
                dueAtLocal = null,
                recurrenceAnchor = null,
                timeZone = timeZone?.id,
                recurrence = recurrence,
                feb29Policy = feb29Policy
            )
        }
        
        // Build the local datetime string with seconds precision (0)
        val localDateTime = selectedDate.atTime(selectedHour, selectedMinute, 0)
        val localDateTimeString = localDateTime.format(LOCAL_SECONDS_FORMATTER)
        
        // For ANNUAL recurrence, the anchor is the same as the due date
        // For other recurrences, anchor is also the same as due date
        val anchorString = localDateTimeString
        
        return PickerMappedTaskFields(
            dueAtLocal = localDateTimeString,
            recurrenceAnchor = anchorString,
            timeZone = timeZone?.id,
            recurrence = recurrence,
            feb29Policy = feb29Policy
        )
    }
    
    /**
     * Validate that a date/time combination is valid for the given recurrence.
     * Returns true if valid, false otherwise.
     * 
     * This is used to determine if the Feb-29 policy dialog should be shown.
     */
    fun requiresFeb29Policy(
        selectedDate: LocalDate?,
        recurrence: Recurrence
    ): Boolean {
        if (selectedDate == null) return false
        if (recurrence != Recurrence.ANNUAL) return false
        
        // Check if it's Feb 29
        return selectedDate.monthValue == 2 && selectedDate.dayOfMonth == 29
    }
}