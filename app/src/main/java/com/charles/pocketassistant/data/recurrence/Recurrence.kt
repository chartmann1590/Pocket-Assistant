package com.charles.pocketassistant.data.recurrence

/**
 * Task recurrence modes. Round 1 ships NONE + ANNUAL as the required minimum;
 * DAILY/WEEKLY/MONTHLY are part of the model and engine so the UI can offer
 * them and later rounds can rely on them without a schema change.
 *
 * Stored in the DB as the enum name (TEXT), default "NONE".
 */
enum class Recurrence {
    NONE,
    DAILY,
    WEEKLY,
    MONTHLY,
    ANNUAL;

    companion object {
        fun fromName(name: String?): Recurrence =
            entries.firstOrNull { it.name == name } ?: NONE
    }
}

/**
 * Policy for an ANNUAL task whose anchor falls on February 29 (a date that only
 * exists in leap years). Stored as the enum name (TEXT), default "FEB_28".
 */
enum class Feb29Policy {
    /** Fire on February 28 in non-leap years. */
    FEB_28,

    /** Fire on March 1 in non-leap years. */
    MAR_1,

    /** No occurrence at all in non-leap years. */
    SKIP;

    companion object {
        fun fromName(name: String?): Feb29Policy =
            entries.firstOrNull { it.name == name } ?: FEB_28
    }
}
