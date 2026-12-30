package com.charles.pocketassistant.ui.calendar

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import com.charles.pocketassistant.R
import com.charles.pocketassistant.data.calendar.CalendarOccurrenceExpander
import com.charles.pocketassistant.data.lists.ListColors
import com.charles.pocketassistant.ui.CalendarViewModel
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Round 20: month Calendar view.
 *
 * Month grid of task occurrences (recurring tasks expanded from their
 * immutable anchor, see [CalendarOccurrenceExpander]); month navigation
 * (prev / next / today); tapping a day shows that day's tasks with exact
 * wall-clock due times, list name + color chip and done state. Task taps
 * open the same edit flow the task list uses (the "tasks" screen) — tasks
 * have no dedicated detail/edit route in the app.
 *
 * Locale-aware: month/day names and the first day of the week come from
 * java.time with the current locale (EN + ES verified).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CalendarScreen(nav: NavHostController, vm: CalendarViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    val cursor = state.cursor
    val today = LocalDate.now(state.zone)

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        monthLabel(cursor, state.locale),
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.calendar_cd_back)
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { vm.previousMonth() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                            contentDescription = stringResource(R.string.calendar_cd_previous_month)
                        )
                    }
                    IconButton(onClick = { vm.nextMonth() }) {
                        Icon(
                            Icons.AutoMirrored.Filled.KeyboardArrowRight,
                            contentDescription = stringResource(R.string.calendar_cd_next_month)
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 12.dp)
        ) {
            // ── Month nav: prev / month-year label / next ─────────────
            MonthHeader(cursor = cursor, onPrev = { vm.previousMonth() }, onNext = { vm.nextMonth() }, onToday = { vm.today() })

            // ── Weekday header row (locale first-day-of-week) ─────────
            WeekdayHeader(cursor = cursor, locale = state.locale)

            // ── Day grid ──────────────────────────────────────────────
            DayGrid(
                cursor = cursor,
                today = today,
                selectedDay = state.selectedDay,
                gridCounts = state.gridCounts,
                onDayClick = vm::selectDay
            )

            Spacer(Modifier.height(12.dp))

            // ── Selected-day occurrence list ──────────────────────────
            val selected = vm.selectedOccurrences()
            if (state.selectedDay > 0) {
                val date = cursor.withDayOfMonth(state.selectedDay)
                Text(
                    stringResource(R.string.calendar_day_heading, dayLabel(date, state.locale)),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(bottom = 6.dp)
                )
                if (selected.isEmpty()) {
                    Text(
                        stringResource(R.string.calendar_day_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    selected.forEach { occ ->
                        // Round-21 DEFECT 4: tapping an occurrence opens the
                        // Tasks screen focused on THAT task (route carries the
                        // task id), not the generic task list.
                        OccurrenceCard(occ, onOpen = { nav.navigate("tasks/${occ.taskId}") })
                        Spacer(Modifier.height(6.dp))
                    }
                }
            } else {
                Text(
                    stringResource(R.string.calendar_pick_day),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** Locale-aware month label, e.g. "December 2026" / "diciembre de 2026". */
private fun monthLabel(date: LocalDate, locale: Locale): String {
    val monthName = date.month.getDisplayName(TextStyle.FULL, locale)
    val capitalized = monthName.replaceFirstChar { it.uppercase(locale) }
    return "$capitalized ${date.year}"
}

/** Locale-aware weekday short label, e.g. "Mon" / "lun". */
private fun weekdayLabel(date: LocalDate, locale: Locale): String {
    val name = date.dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
    return name.replaceFirstChar { it.uppercase(locale) }
}

/** Locale-aware day label, e.g. "Tue, Dec 29". */
private fun dayLabel(date: LocalDate, locale: Locale): String {
    val fmt = DateTimeFormatter.ofPattern("EEE, MMM d", locale)
    return date.format(fmt)
}

@Composable
private fun MonthHeader(cursor: LocalDate, onPrev: () -> Unit, onNext: () -> Unit, onToday: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onPrev) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                contentDescription = stringResource(R.string.calendar_cd_previous_month)
            )
        }
        Text(
            monthLabel(cursor, Locale.getDefault()),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
            textAlign = TextAlign.Center
        )
        IconButton(onClick = onNext) {
            Icon(
                Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = stringResource(R.string.calendar_cd_next_month)
            )
        }
        // "Today" jump button.
        IconButton(onClick = onToday) {
            Text(
                stringResource(R.string.calendar_today),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun WeekdayHeader(cursor: LocalDate, locale: Locale) {
    // First day of the week per locale (java.time default: Sunday in en-US,
    // Monday in es-ES), so the header and the grid stay aligned.
    val firstDay = java.time.temporal.WeekFields.of(locale).firstDayOfWeek
    Row(modifier = Modifier.fillMaxWidth()) {
        for (i in 0 until 7) {
            val dow = firstDay.plus(i.toLong())
            // Any date with that weekday works for display names.
            val sample = YearMonth.from(cursor).atDay(1)
                .with(java.time.DayOfWeek.of(dow.value))
            Text(
                weekdayLabel(sample, locale),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center
            )
        }
    }
}

@Composable
private fun DayGrid(
    cursor: LocalDate,
    today: LocalDate,
    selectedDay: Int,
    gridCounts: Map<Int, Int>,
    onDayClick: (Int) -> Unit
) {
    val firstDay = java.time.temporal.WeekFields.of(Locale.getDefault()).firstDayOfWeek
    val firstOfMonth = cursor.withDayOfMonth(1)
    // Leading blanks so day 1 lands under the correct weekday column.
    val leadingBlanks = ((firstOfMonth.dayOfWeek.value - firstDay.value) + 7) % 7
    val daysInMonth = cursor.lengthOfMonth()
    val cellCount = leadingBlanks + daysInMonth
    val totalRows = (cellCount + 6) / 7

    Column {
        for (row in 0 until totalRows) {
            Row(modifier = Modifier.fillMaxWidth()) {
                for (col in 0 until 7) {
                    val cell = row * 7 + col
                    val day = cell - leadingBlanks + 1
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        if (day in 1..daysInMonth) {
                            DayCell(
                                day = day,
                                isToday = cursor.year == today.year &&
                                    cursor.monthValue == today.monthValue && day == today.dayOfMonth,
                                isSelected = day == selectedDay,
                                count = gridCounts[day] ?: 0,
                                onClick = { onDayClick(day) }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DayCell(day: Int, isToday: Boolean, isSelected: Boolean, count: Int, onClick: () -> Unit) {
    val container = when {
        isSelected -> MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
        isToday -> MaterialTheme.colorScheme.secondaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(2.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(container)
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text(
            "$day",
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Normal,
            color = if (isToday || isSelected)
                MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurface
        )
        if (count > 0) {
            Text(
                "$count",
                style = MaterialTheme.typography.labelSmall,
                color = if (isSelected)
                    MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 10.sp
            )
        }
    }
}

/**
 * One occurrence row: exact due time (wall clock in the task's own timezone),
 * title, list name + color chip (round-17 pattern), done state struck/dimmed.
 */
@Composable
private fun OccurrenceCard(occ: CalendarOccurrenceExpander.Occurrence, onOpen: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen),
        shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (occ.isDone)
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
            else MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (occ.isDone) 0.dp else 1.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Exact wall-clock due time in the task's own timezone.
            val time = String.format(Locale.getDefault(), "%02d:%02d", occ.wallHour, occ.wallMinute)
            Text(
                time,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    occ.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (occ.isDone) FontWeight.Normal else FontWeight.Medium,
                    textDecoration = if (occ.isDone) TextDecoration.LineThrough else TextDecoration.None,
                    color = if (occ.isDone)
                        MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!occ.listName.isNullOrBlank()) {
                    val listColor = ListColors.colorForList(occ.listName)
                    Card(
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(containerColor = listColor.copy(alpha = 0.2f)),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                    ) {
                        Text(
                            occ.listName,
                            style = MaterialTheme.typography.labelSmall,
                            color = listColor,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }
        }
    }
}