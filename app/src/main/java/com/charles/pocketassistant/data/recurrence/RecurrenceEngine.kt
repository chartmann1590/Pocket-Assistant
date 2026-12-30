package com.charles.pocketassistant.data.recurrence

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * Pure-Kotlin recurrence engine. No Android dependencies, fully unit-testable
 * on the JVM.
 *
 * Canonical representation for a recurring task:
 *   - [LocalDateTime] wall time (seconds precision) — stored as ISO string
 *   - [ZoneId] (IANA id, e.g. "America/New_York") — stored as string
 *
 * This is deliberately NOT epoch millis: an annual 09:00 Europe/Madrid task
 * must fire at 09:00 Madrid local time after DST changes and after an
 * export/import round-trip, which only holds if the wall time + zone id are
 * stored rather than a fixed instant.
 *
 * DST rules:
 *   - Spring-forward gap (e.g. 02:30 does not exist on the target date):
 *     shift forward to the first valid instant of the new offset.
 *   - Fall-back overlap (e.g. 02:30 occurs twice on the target date):
 *     pick the FIRST occurrence (earlier offset).
 *
 * Feb 29 anchors: resolved per the task's [Feb29Policy]
 *   (FEB_28 -> Feb 28, MAR_1 -> Mar 1, SKIP -> no occurrence that year).
 *
 * Month-end clamping: a MONTHLY anchor on the 31st fires on the last day of
 * shorter months (30 / 28 / 29).
 */
object RecurrenceEngine {

    /** Always emits seconds, even when they are zero. */
    private val LOCAL_SECONDS: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

    /**
     * First occurrence strictly after [afterMillis] (epoch millis), or null for
     * NONE recurrences or unparseable anchors.
     *
     * [dueAtLocal] is the ISO local date-time anchor with seconds, e.g.
     * "2027-03-15T09:00:00". [timeZone] is an IANA id; null means the device
     * default zone at call time.
     */
    fun nextOccurrence(
        recurrence: Recurrence,
        dueAtLocal: String?,
        timeZone: String?,
        afterMillis: Long,
        feb29Policy: Feb29Policy = Feb29Policy.FEB_28
    ): Long? {
        if (recurrence == Recurrence.NONE) return null
        val base = parseLocal(dueAtLocal) ?: return null
        val zone = resolveZone(timeZone)
        val after = instantToWall(afterMillis, zone)
        return when (recurrence) {
            Recurrence.DAILY -> dailyNext(base, zone, after)?.toInstant()?.toEpochMilli()
            Recurrence.WEEKLY -> weeklyNext(base, zone, after)
            Recurrence.MONTHLY -> monthlyNext(base, zone, after)
            Recurrence.ANNUAL -> annualNext(base, zone, after, feb29Policy)
            Recurrence.NONE -> null
        }
    }

    /**
     * All occurrences whose instant lies in [startMillis, endMillis) for a
     * recurring task. For NONE, returns the single due date when it falls in
     * the window. Occurrences are ascending and de-duplicated.
     */
    fun occurrencesInWindow(
        recurrence: Recurrence,
        dueAtLocal: String?,
        timeZone: String?,
        startMillis: Long,
        endMillis: Long,
        feb29Policy: Feb29Policy = Feb29Policy.FEB_28,
        maxOccurrences: Int = 400
    ): List<Long> {
        val base = parseLocal(dueAtLocal) ?: return emptyList()
        val zone = resolveZone(timeZone)
        if (recurrence == Recurrence.NONE) {
            val millis = resolveWallTime(base, zone).toInstant().toEpochMilli()
            return if (millis in startMillis until endMillis) listOf(millis) else emptyList()
        }
        val out = LinkedHashSet<Long>()
        // Start from the first anchor occurrence at-or-after the window start.
        var cursor = firstOccurrenceAtOrAfter(base, zone, instantToWall(startMillis, zone), feb29Policy)
        var guard = 0
        while (cursor != null && guard++ < maxOccurrences) {
            val millis = cursor.toInstant().toEpochMilli()
            if (millis >= endMillis) break
            if (millis >= startMillis) out += millis
            cursor = advance(cursor, base, zone, recurrence, feb29Policy)
        }
        return out.toList()
    }

    /**
     * Completion-advance: given the task was completed at [completedAtMillis]
     * (epoch millis), returns the next due date for the recurring task. The
     * anchor (month/day + wall time + zone + policy) is NOT changed — only the
     * due date moves forward. For NONE returns null ("no change requested";
     * callers keep the old due date).
     */
    fun advanceAfterCompletion(
        recurrence: Recurrence,
        dueAtLocal: String?,
        timeZone: String?,
        completedAtMillis: Long,
        feb29Policy: Feb29Policy = Feb29Policy.FEB_28
    ): Long? = nextOccurrence(
        recurrence = recurrence,
        dueAtLocal = dueAtLocal,
        timeZone = timeZone,
        afterMillis = completedAtMillis,
        feb29Policy = feb29Policy
    )

    // --- internals -----------------------------------------------------------

    private fun parseLocal(value: String?): LocalDateTime? {
        val v = value?.trim() ?: return null
        if (v.isEmpty()) return null
        return runCatching {
            // Accept "2027-03-15T09:00:00", "2027-03-15T09:00", and date-only
            // "2027-03-15" forms. JSON/CSV imports can carry date-only anchors
            // (e.g. "2027-04-04"); a date-only anchor means midnight local.
            when (v.length) {
                10 -> LocalDateTime.parse(v + "T00:00:00")
                16 -> LocalDateTime.parse(v + ":00")
                else -> LocalDateTime.parse(v)
            }
        }.getOrNull()
    }

    private fun resolveZone(id: String?): ZoneId =
        if (id.isNullOrBlank()) ZoneId.systemDefault() else ZoneId.of(id)

    /**
     * Resolve a wall time to a valid instant in [zone]:
     *  - gap (spring forward): java.time resolves forward automatically to the
     *    first valid instant (offset shift), which matches our rule.
     *  - overlap (fall back): [ZonedDateTime.of] picks the earlier offset,
     *    i.e. the FIRST occurrence, which matches our rule.
     */
    private fun resolveWallTime(wall: LocalDateTime, zone: ZoneId): ZonedDateTime =
        ZonedDateTime.of(wall, zone)

    private fun instantToWall(millis: Long, zone: ZoneId): LocalDateTime =
        Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime()

    /**
     * First anchor occurrence at-or-after [from] (wall time), applying the
     * Feb-29 policy. Used to seed the window iteration.
     */
    private fun firstOccurrenceAtOrAfter(
        base: LocalDateTime,
        zone: ZoneId,
        from: LocalDateTime,
        feb29Policy: Feb29Policy
    ): ZonedDateTime? {
        var years = 0
        while (years < 200) {
            val targetYear = base.year + years
            // For Feb-29 anchors, resolve via policy (withYear throws on non-leap years).
            val candidate = resolveFeb29Fallback(base, targetYear, feb29Policy)
            if (candidate == null) {
                // SKIP policy in a non-leap year: move to the next year.
                years++
                continue
            }
            val zdt = resolveWallTime(candidate, zone)
            if (!zdt.toLocalDateTime().isBefore(from)) return zdt
            years++
        }
        return null
    }

    /**
     * Apply the Feb-29 policy to a candidate wall time. Only Feb-29 anchors are
     * affected; other dates pass through unchanged. Returns null when the
     * policy is SKIP and the year is not a leap year.
     */
    private fun applyFeb29Policy(wall: LocalDateTime, policy: Feb29Policy): LocalDateTime? {
        val isFeb29Anchor = wall.monthValue == 2 && wall.dayOfMonth == 29
        if (!isFeb29Anchor) return wall
        val isLeap = wall.year % 4 == 0 && (wall.year % 100 != 0 || wall.year % 400 == 0)
        return if (isLeap) {
            wall // leap year: Feb 29 exists, use it
        } else {
            when (policy) {
                Feb29Policy.FEB_28 -> wall.withDayOfMonth(28)
                Feb29Policy.MAR_1 -> wall.withMonth(3).withDayOfMonth(1)
                Feb29Policy.SKIP -> null
            }
        }
    }

    /** First daily occurrence strictly after [after] (wall time). */
    private fun dailyNext(base: LocalDateTime, zone: ZoneId, after: LocalDateTime): ZonedDateTime? {
        // Round-3c defect D: arithmetic step instead of repeat(400) so daily
        // tasks anchored more than 400 days ago still work. Matches the
        // original loop semantics: the anchor date itself is never returned
        // (the task is due ON the anchor date, so the first candidate is
        // always anchor+1 at the earliest), even when the anchor is strictly
        // after [after] (early completion).
        val daysFromBase = java.time.temporal.ChronoUnit.DAYS.between(base.toLocalDate(), after.toLocalDate())
        // daysFromBase >= 0: anchor is at-or-before [after] -> first candidate
        //   is anchor + daysFromBase + 1. daysFromBase < 0: anchor is after
        //   [after] -> first candidate is anchor + 1 (anchor date consumed).
        var step = if (daysFromBase >= 0) daysFromBase + 1 else 1L
        while (true) {
            val zdt = resolveWallTime(base.toLocalDate().plusDays(step).atTime(base.toLocalTime()), zone)
            if (zdt.toLocalDateTime().isAfter(after)) return zdt
            if (daysFromBase < 0 && step > 100000) return null // safety valve
            step++
        }
    }

    private fun weeklyNext(base: LocalDateTime, zone: ZoneId, after: LocalDateTime): Long? {
        // Round-3c defect D: arithmetic step instead of repeat(5200).
        // Same weekday-of-week and time as the anchor. [after] is normally
        // after [base], so step forward from the anchor's week index. Matches
        // the original loop: the anchor week itself is never returned (the task
        // is due ON the anchor date), so when the anchor is after [after] the
        // first candidate is anchor + 1 week.
        val daysFromBase = java.time.temporal.ChronoUnit.DAYS.between(base.toLocalDate(), after.toLocalDate())
        var weeks = if (daysFromBase >= 0) daysFromBase / 7 else 1L
        while (weeks < 100_000) { // safety valve (~1900 years)
            val zdt = resolveWallTime(base.toLocalDate().plusWeeks(weeks).atTime(base.toLocalTime()), zone)
            if (zdt.toLocalDateTime().isAfter(after)) {
                return zdt.toInstant().toEpochMilli()
            }
            weeks++
        }
        return null
    }

    private fun monthlyNext(base: LocalDateTime, zone: ZoneId, after: LocalDateTime): Long? {
        // Round-3c defect D: arithmetic step instead of repeat(1200). The
        // anchor day is clamped to shorter months; clamping is per-candidate,
        // so chained completions in clamped months (e.g. Jan 31 anchor) chain
        // correctly: from Apr 30 the next occurrence is May 31. Matches the
        // original loop: the anchor month itself is never returned, so when the
        // anchor is after [after] the first candidate is anchor + 1 month.
        val monthsFromBase = java.time.temporal.ChronoUnit.MONTHS.between(
            java.time.YearMonth.from(base.toLocalDate()),
            java.time.YearMonth.from(after)
        )
        var months = if (monthsFromBase >= 0) monthsFromBase else 1L
        val anchorDay = base.dayOfMonth
        while (months < 100_000) { // safety valve (~8300 years)
            val targetYearMonth = java.time.YearMonth.from(base.toLocalDate()).plusMonths(months)
            val day = minOf(anchorDay, targetYearMonth.lengthOfMonth())
            val zdt = resolveWallTime(targetYearMonth.atDay(day).atTime(base.toLocalTime()), zone)
            if (zdt.toLocalDateTime().isAfter(after)) {
                return zdt.toInstant().toEpochMilli()
            }
            months++
        }
        return null
    }

    private fun annualNext(
        base: LocalDateTime,
        zone: ZoneId,
        after: LocalDateTime,
        policy: Feb29Policy
    ): Long? {
        // Round-3c defect D: arithmetic step instead of repeat(200). [after] is
        // normally after [base], so start from the anchor's year index. Matches
        // the original loop: the anchor year itself is never returned, so when
        // the anchor is after [after] the first candidate is anchor + 1 year.
        val yearsFromBase = after.year - base.year
        var years = if (yearsFromBase >= 0) yearsFromBase else 1
        while (years < 100_000) { // safety valve
            val targetYear = base.year + years
            val candidate = resolveFeb29Fallback(base, targetYear, policy)
            if (candidate == null) {
                // SKIP policy in a non-leap year: move to the next year.
                years++
                continue
            }
            val zdt = resolveWallTime(candidate, zone)
            if (zdt.toLocalDateTime().isAfter(after)) {
                return zdt.toInstant().toEpochMilli()
            }
            years++
        }
        return null
    }

    /**
     * When [base] is a Feb-29 anchor and [targetYear] is not a leap year,
     * [LocalDateTime.withYear] throws. Resolve to the policy-appropriate date
     * in [targetYear] instead: FEB_28 -> Feb 28, MAR_1 -> Mar 1, SKIP -> null.
     */
    private fun resolveFeb29Fallback(base: LocalDateTime, targetYear: Int, policy: Feb29Policy): LocalDateTime? {
        val isFeb29 = base.monthValue == 2 && base.dayOfMonth == 29
        if (!isFeb29) return base.withYear(targetYear) // non-Feb-29 anchor should not throw
        val isLeap = targetYear % 4 == 0 && (targetYear % 100 != 0 || targetYear % 400 == 0)
        val date = when {
            isLeap -> java.time.LocalDate.of(targetYear, 2, 29)
            policy == Feb29Policy.FEB_28 -> java.time.LocalDate.of(targetYear, 2, 28)
            policy == Feb29Policy.MAR_1 -> java.time.LocalDate.of(targetYear, 3, 1)
            else -> null // SKIP
        } ?: return null
        return date.atTime(base.toLocalTime())
    }

    /** Step one occurrence forward from [current] for the given recurrence. */
    private fun advance(
        current: ZonedDateTime,
        base: LocalDateTime,
        zone: ZoneId,
        recurrence: Recurrence,
        policy: Feb29Policy
    ): ZonedDateTime? {
        return when (recurrence) {
            Recurrence.DAILY -> {
                val next = current.toLocalDate().plusDays(1).atTime(base.toLocalTime())
                resolveWallTime(next, zone)
            }
            Recurrence.WEEKLY -> {
                val next = current.toLocalDate().plusWeeks(1).atTime(base.toLocalTime())
                resolveWallTime(next, zone)
            }
            Recurrence.MONTHLY -> {
                val anchorDay = base.dayOfMonth
                val target = current.toLocalDate().plusMonths(1)
                val day = minOf(anchorDay, target.lengthOfMonth())
                resolveWallTime(target.withDayOfMonth(day).atTime(base.toLocalTime()), zone)
            }
            Recurrence.ANNUAL -> {
                // For ANNUAL, try successive years until we find one that's valid.
                // This handles SKIP policy: non-leap years return null, so keep trying.
                var yearOffset = 1
                while (yearOffset <= 200) {
                    val targetYear = current.year + yearOffset
                    // For Feb-29 anchors, resolve via policy (withYear throws on non-leap years).
                    val candidate = resolveFeb29Fallback(base, targetYear, policy)
                    if (candidate == null) {
                        // SKIP policy in a non-leap year: move to the next year.
                        yearOffset++
                        continue
                    }
                    return resolveWallTime(candidate, zone)
                }
                return null
            }
            Recurrence.NONE -> null
        }
    }

    /**
     * Convert an epoch-millis instant into its wall-time string in [timeZone]
     * (used when seeding dueAtLocal from a legacy dueAt value). Seconds
     * precision; milliseconds are truncated.
     */
    fun millisToLocalString(millis: Long, timeZone: String?): String {
        val zone = resolveZone(timeZone)
        val ldt = Instant.ofEpochMilli(millis).atZone(zone).toLocalDateTime()
            .truncatedTo(ChronoUnit.SECONDS)
        return ldt.format(LOCAL_SECONDS)
    }

    /**
     * Convert a local date-time string + zone to epoch millis (null on parse
     * failure). DST gaps resolve forward, overlaps pick the first occurrence.
     */
    fun localStringToMillis(local: String?, timeZone: String?): Long? {
        val ldt = parseLocal(local) ?: return null
        val zone = resolveZone(timeZone)
        return resolveWallTime(ldt, zone).toInstant().toEpochMilli()
    }
}