package com.charles.pocketassistant.ui.tasks

import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.Label
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.TabRowDefaults
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.material3.Text
import androidx.compose.material3.TimePicker
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import com.charles.pocketassistant.R
import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.PickerMappedTaskFields
import com.charles.pocketassistant.data.recurrence.PickerToTaskMapper
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.ui.TasksViewModel
import com.charles.pocketassistant.ui.components.SimpleInput
import com.charles.pocketassistant.ui.theme.LocalExtendedColors
import java.text.SimpleDateFormat
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale

private val ISO_SECONDS: DateTimeFormatter =
    DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss")

/**
 * Snapshot of pending task data captured before showing the Feb-29 policy dialog.
 * This ensures the task can be created from the snapshot on policy choice,
 * preserving all user input even if the dialog is cancelled.
 */
data class PendingTaskSnapshot(
    val title: String,
    val selectedDate: java.time.LocalDate?,
    val selectedHour: Int,
    val selectedMinute: Int,
    val recurrence: Recurrence,
    val timeZone: java.time.ZoneId?,
    val listName: String?
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(
    nav: NavHostController,
    vm: TasksViewModel = hiltViewModel(),
    focusTaskId: String? = null
) {
    val today by vm.today.collectAsState()
    val upcoming by vm.upcoming.collectAsState()
    val open by vm.open.collectAsState()
    val done by vm.done.collectAsState()
    var tab by remember { mutableStateOf(0) }
    // Round-21 DEFECT 4: calendar tap arrives via focusTaskId; select the tab
    // that contains the task, then focus the row (see LaunchedEffect below).
    val focusHandled = remember { mutableStateOf(false) }
    LaunchedEffect(focusTaskId, today, upcoming, done) {
        if (!focusHandled.value && focusTaskId != null) {
            val inToday = today.any { it.id == focusTaskId }
            val inUpcoming = upcoming.any { it.id == focusTaskId }
            val inDone = done.any { it.id == focusTaskId }
            tab = when {
                inToday -> 0
                inUpcoming -> 1
                inDone -> 2
                else -> tab
            }
            if (inToday || inUpcoming || inDone) {
                focusHandled.value = true
                vm.setFocusedTask(focusTaskId)
            }
        }
    }
    val focusedTaskId by vm.focusedTaskId.collectAsState()
    var newTask by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf(Recurrence.NONE) }
    var showRepeatMenu by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var selectedDate by remember { mutableStateOf(java.time.LocalDate.now()) }
    var selectedHour by remember { mutableStateOf(12) }
    var selectedMinute by remember { mutableStateOf(0) }
    var showFeb29PolicyDialog by remember { mutableStateOf(false) }
    var pendingTaskSnapshot by remember { mutableStateOf<PendingTaskSnapshot?>(null) }
    // Round 17: list selection at creation + list filter. selectedList is the
    // list chosen in the picker (null = none); filterList is the active filter
    // chip (null = All).
    val listNames by vm.listNames.collectAsState()
    var selectedList by remember { mutableStateOf<String?>(null) }
    var showListMenu by remember { mutableStateOf(false) }
    var filterList by remember { mutableStateOf<String?>(null) }
    val tabs = listOf(stringResource(R.string.tasks_tab_today), stringResource(R.string.tasks_tab_upcoming), stringResource(R.string.tasks_tab_done))
    val repeatLabels = mapOf(
        Recurrence.NONE to stringResource(R.string.tasks_repeat_once),
        Recurrence.DAILY to stringResource(R.string.tasks_repeat_daily),
        Recurrence.WEEKLY to stringResource(R.string.tasks_repeat_weekly),
        Recurrence.MONTHLY to stringResource(R.string.tasks_repeat_monthly),
        Recurrence.ANNUAL to stringResource(R.string.tasks_repeat_annually)
    )

    // Helper function to create task from snapshot with policy
    val createTaskFromSnapshot: (Feb29Policy?) -> Unit = { policy ->
        val snapshot = pendingTaskSnapshot
        if (snapshot != null) {
            val zoneId = snapshot.timeZone?.id ?: java.time.ZoneId.systemDefault().id
            val mapped = PickerToTaskMapper.mapToTaskFields(
                selectedDate = snapshot.selectedDate,
                selectedHour = snapshot.selectedHour,
                selectedMinute = snapshot.selectedMinute,
                recurrence = snapshot.recurrence,
                feb29Policy = policy,
                timeZone = snapshot.timeZone
            )
            
            if (snapshot.recurrence == Recurrence.NONE) {
                // Round-2d defect 1: a one-time task with a picked date keeps
                // it. dueAtLocal/timeZone are persisted and dueAt is computed
                // in the task's own zone (same engine as recurring tasks).
                vm.addManualTask(
                    title = snapshot.title,
                    dueAtLocal = mapped.dueAtLocal,
                    timeZone = mapped.timeZone ?: zoneId,
                    listName = snapshot.listName
                )
            } else {
                vm.addRecurringTask(
                    title = snapshot.title,
                    dueAtLocal = mapped.dueAtLocal ?: "",
                    timeZone = mapped.timeZone ?: zoneId,
                    recurrence = mapped.recurrence,
                    feb29Policy = mapped.feb29Policy ?: Feb29Policy.FEB_28,
                    listName = snapshot.listName
                )
            }
            
            // Clear inputs only AFTER task is created
            newTask = ""
            repeat = Recurrence.NONE
            selectedList = null
            pendingTaskSnapshot = null
        }
        showFeb29PolicyDialog = false
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.tasks_title), fontWeight = FontWeight.Bold)
                        // Round-3c defect F: count shows the tab's OWN list;
                        // no `ifEmpty { open }` fallback that mislabels open
                        // tasks as "today tasks" when today is empty.
                        val count = when (tab) {
                            0 -> today.size
                            1 -> upcoming.size
                            else -> done.size
                        }
                        val countRes = when (tab) {
                            0 -> R.string.tasks_tab_count_today
                            1 -> R.string.tasks_tab_count_upcoming
                            else -> R.string.tasks_tab_count_done
                        }
                        Text(
                            stringResource(countRes, count),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { nav.navigate("import_export") }) {
                        Icon(
                            Icons.Outlined.FileDownload,
                            contentDescription = stringResource(R.string.tasks_cd_import_export),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            )
        }
    ) { p ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(p)
        ) {
            TabRow(
                selectedTabIndex = tab,
                containerColor = MaterialTheme.colorScheme.surface,
                indicator = { tabPositions ->
                    TabRowDefaults.SecondaryIndicator(
                        modifier = Modifier.tabIndicatorOffset(tabPositions[tab]),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            ) {
                tabs.forEachIndexed { index, title ->
                    Tab(
                        selected = tab == index,
                        onClick = { tab = index },
                        text = {
                            Text(
                                title,
                                fontWeight = if (tab == index) FontWeight.SemiBold else FontWeight.Normal
                            )
                        }
                    )
                }
            }

            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SimpleInput(
                        stringResource(R.string.tasks_add_hint),
                        newTask,
                        { newTask = it },
                        Modifier.weight(1f)
                    )
                    Box {
                        IconButton(onClick = { showRepeatMenu = true }) {
                            Icon(
                                Icons.Default.Repeat,
                                contentDescription = stringResource(R.string.tasks_cd_repeat, repeatLabels[repeat].orEmpty()),
                                tint = if (repeat == Recurrence.NONE)
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                else MaterialTheme.colorScheme.primary
                            )
                        }
                        DropdownMenu(
                            expanded = showRepeatMenu,
                            onDismissRequest = { showRepeatMenu = false }
                        ) {
                            Recurrence.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(repeatLabels[option] ?: option.name) },
                                    onClick = {
                                        repeat = option
                                        showRepeatMenu = false
                                    }
                                )
                            }
                        }
                    }
                    // Round 17: list picker — choose (or clear) the list for
                    // the task being typed. Existing lists appear as options.
                    Box {
                        IconButton(onClick = { showListMenu = true }) {
                            Icon(
                                Icons.Outlined.Label,
                                contentDescription = stringResource(
                                    R.string.tasks_cd_pick_list
                                ) + if (selectedList != null) ": ${selectedList}" else "",
                                tint = if (selectedList != null)
                                    com.charles.pocketassistant.data.lists.ListColors.colorForList(selectedList)
                                else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        DropdownMenu(
                            expanded = showListMenu,
                            onDismissRequest = { showListMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text(stringResource(R.string.tasks_filter_all)) },
                                onClick = {
                                    selectedList = null
                                    showListMenu = false
                                }
                            )
                            listNames.forEach { name ->
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            name,
                                            color = com.charles.pocketassistant.data.lists.ListColors.colorForList(name)
                                        )
                                    },
                                    onClick = {
                                        selectedList = name
                                        showListMenu = false
                                    }
                                )
                            }
                        }
                    }
                    IconButton(onClick = { showDatePicker = true }) {
                        Icon(
                            // Round-3c defect F.7: a calendar glyph, not the
                            // same plus used by the Add-task button — two
                            // identical buttons next to each other read as a
                            // duplicate action.
                            Icons.Outlined.Event,
                            contentDescription = stringResource(R.string.tasks_cd_pick_date),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = {
                            if (newTask.isNotBlank()) {
                                val zoneId = java.time.ZoneId.systemDefault()
                                
                                // Check if date is Feb 29 and recurrence is ANNUAL
                                if (repeat == Recurrence.ANNUAL && PickerToTaskMapper.requiresFeb29Policy(selectedDate, repeat)) {
                                    // Capture snapshot BEFORE showing dialog
                                    pendingTaskSnapshot = PendingTaskSnapshot(
                                        title = newTask,
                                        selectedDate = selectedDate,
                                        selectedHour = selectedHour,
                                        selectedMinute = selectedMinute,
                                        recurrence = repeat,
                                        timeZone = zoneId,
                                        listName = selectedList
                                    )
                                    showFeb29PolicyDialog = true
                                } else {
                                    // Create task directly with picker values
                                    val mapped = PickerToTaskMapper.mapToTaskFields(
                                        selectedDate = selectedDate,
                                        selectedHour = selectedHour,
                                        selectedMinute = selectedMinute,
                                        recurrence = repeat,
                                        feb29Policy = null,
                                        timeZone = zoneId
                                    )
                                    
                                    if (repeat == Recurrence.NONE) {
                                        // Round-2d defect 1: one-time task with
                                        // a picked date keeps it (see above).
                                        vm.addManualTask(
                                            title = newTask,
                                            dueAtLocal = mapped.dueAtLocal,
                                            timeZone = mapped.timeZone ?: zoneId.id,
                                            listName = selectedList
                                        )
                                    } else {
                                        vm.addRecurringTask(
                                            title = newTask,
                                            dueAtLocal = mapped.dueAtLocal ?: "",
                                            timeZone = mapped.timeZone ?: zoneId.id,
                                            recurrence = mapped.recurrence,
                                            listName = selectedList
                                        )
                                    }
                                    newTask = ""
                                    repeat = Recurrence.NONE
                                    selectedList = null
                                }
                            }
                        }
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = stringResource(R.string.tasks_cd_add_task),
                            tint = if (newTask.isNotBlank()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                    }
                }
                
                // Show currently selected date/time so user sees what will be
                // saved. Round-2d defect 1: shown for one-time tasks too —
                // the picker now persists the date for NONE recurrence as
                // well, so hiding it was misleading.
                if (newTask.isNotBlank()) {
                    val dateFormatter = java.text.SimpleDateFormat("MMM d, yyyy", java.util.Locale.getDefault())
                    val timeFormatter = java.text.SimpleDateFormat("h:mm a", java.util.Locale.getDefault())
                    val selectedDateTime = "${dateFormatter.format(java.util.Date.from(selectedDate.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant()))} at ${timeFormatter.format(java.util.Date.from(selectedDate.atTime(selectedHour, selectedMinute).atZone(java.time.ZoneId.systemDefault()).toInstant()))}"
                    
                    Text(
                        stringResource(R.string.tasks_due_label, selectedDateTime),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            // Round-3c defect F: list shows the tab's OWN tasks; overdue open
            // tasks now surface in Today via the observeToday query change.
            val list = when (tab) {
                0 -> today
                1 -> upcoming
                else -> done
            }

            // Round 17: filter the shown tasks by list (chip row above the
            // list). "All" clears the filter.
            val filteredList = filterList?.let { f -> list.filter { it.listName == f } } ?: list

            if (listNames.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        stringResource(R.string.tasks_filter_list_header),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    FilterChip(
                        selected = filterList == null,
                        onClick = { filterList = null },
                        label = { Text(stringResource(R.string.tasks_filter_all)) }
                    )
                    listNames.forEach { name ->
                        val color = com.charles.pocketassistant.data.lists.ListColors.colorForList(name)
                        FilterChip(
                            selected = filterList == name,
                            onClick = { filterList = if (filterList == name) null else name },
                            label = {
                                Text(
                                    name,
                                    color = if (filterList == name) color else MaterialTheme.colorScheme.onSurface
                                )
                            },
                            colors = androidx.compose.material3.FilterChipDefaults.filterChipColors(
                                selectedContainerColor = color.copy(alpha = 0.25f)
                            )
                        )
                    }
                }
            }

            if (filteredList.isEmpty()) {
                TaskEmptyState(tab = tabs[tab])
            } else {
                val listState = rememberLazyListState()
                // Round-21 DEFECT 4: scroll the calendar-focused task into view
                // and give its row a temporary highlight.
                val focusIndex = focusedTaskId?.let { fid ->
                    filteredList.indexOfFirst { it.id == fid }
                }?.takeIf { it >= 0 }
                LaunchedEffect(focusIndex) {
                    if (focusIndex != null) listState.animateScrollToItem(focusIndex)
                }
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filteredList, key = { it.id }) { task ->
                        TaskCard(
                            task = task,
                            focused = task.id == focusedTaskId,
                            onToggle = { vm.toggle(task) }
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
                }
                // Focus is one-shot: clear it so later toggles/refreshes don't
                // re-scroll or keep the highlight.
                LaunchedEffect(focusedTaskId) {
                    if (focusedTaskId != null) {
                        kotlinx.coroutines.delay(2000)
                        vm.consumeFocusedTask()
                    }
                }
            }
        }
    }

    // Date picker dialog
    if (showDatePicker) {
        val datePickerState = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showDatePicker = false },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        datePickerState.selectedDateMillis?.let { millis ->
                            selectedDate = java.time.Instant.ofEpochMilli(millis)
                                .atZone(java.time.ZoneId.of("UTC"))
                                .toLocalDate()
                        }
                        showDatePicker = false
                        showTimePicker = true
                    }
                ) { Text(stringResource(R.string.tasks_dialog_ok)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showDatePicker = false }) { Text(stringResource(R.string.tasks_dialog_cancel)) }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    // Time picker dialog
    if (showTimePicker) {
        val timePickerState = rememberTimePickerState(
            initialHour = selectedHour,
            initialMinute = selectedMinute,
            is24Hour = false
        )
        DatePickerDialog(
            onDismissRequest = { showTimePicker = false },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        selectedHour = timePickerState.hour
                        selectedMinute = timePickerState.minute
                        showTimePicker = false
                    }
                ) { Text(stringResource(R.string.tasks_dialog_ok)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showTimePicker = false }) { Text(stringResource(R.string.tasks_dialog_cancel)) }
            }
        ) {
            TimePicker(state = timePickerState)
        }
    }

    // Feb-29 policy dialog for ANNUAL recurrence on Feb 29
    if (showFeb29PolicyDialog) {
        DatePickerDialog(
            onDismissRequest = {
                // Cancel does NOT lose typed data - snapshot is preserved
                showFeb29PolicyDialog = false
            },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        // Use default policy FEB_28
                        createTaskFromSnapshot(Feb29Policy.FEB_28)
                    }
                ) { Text(stringResource(R.string.tasks_dialog_ok)) }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        // Cancel does NOT lose typed data - snapshot is preserved
                        showFeb29PolicyDialog = false
                    }
                ) { Text(stringResource(R.string.tasks_dialog_cancel)) }
            }
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    stringResource(R.string.tasks_feb29_prompt),
                    style = MaterialTheme.typography.bodyMedium
                )
                Feb29Policy.entries.forEach { policy ->
                    androidx.compose.material3.TextButton(
                        onClick = {
                            createTaskFromSnapshot(policy)
                        }
                    ) {
                        Text(
                            when (policy) {
                                Feb29Policy.FEB_28 -> stringResource(R.string.tasks_feb29_use_feb28)
                                Feb29Policy.MAR_1 -> stringResource(R.string.tasks_feb29_use_mar1)
                                Feb29Policy.SKIP -> stringResource(R.string.tasks_feb29_skip_year)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskCard(task: TaskEntity, focused: Boolean = false, onToggle: () -> Unit) {
    val ext = LocalExtendedColors.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        border = if (focused) {
            androidx.compose.foundation.BorderStroke(
                2.dp,
                MaterialTheme.colorScheme.primary
            )
        } else null,
        colors = CardDefaults.cardColors(
            containerColor = if (task.isDone)
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
            else MaterialTheme.colorScheme.surface
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = if (task.isDone) 0.dp else 1.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            IconButton(
                onClick = onToggle,
                modifier = Modifier.size(24.dp)
            ) {
                Icon(
                    if (task.isDone) Icons.Outlined.CheckCircle else Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = if (task.isDone) stringResource(R.string.tasks_cd_mark_undone) else stringResource(R.string.tasks_cd_mark_done),
                    tint = if (task.isDone) ext.success else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier.size(22.dp)
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    task.title,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (task.isDone) FontWeight.Normal else FontWeight.Medium,
                    textDecoration = if (task.isDone) TextDecoration.LineThrough else TextDecoration.None,
                    color = if (task.isDone) MaterialTheme.colorScheme.onSurfaceVariant
                    else MaterialTheme.colorScheme.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (!task.details.isNullOrBlank()) {
                    Text(
                        task.details,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (task.dueAt != null && task.dueAt > 0) {
                    // Round-3c defect F.7: include the year when it differs
                    // from this year, so an old/overdue date doesn't read as
                    // "today last year".
                    val dueDate = Date(task.dueAt)
                    val dueFmt = if (java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) !=
                        java.util.Calendar.getInstance().apply { time = dueDate }.get(java.util.Calendar.YEAR)
                    ) {
                        SimpleDateFormat("MMM d, yyyy, h:mm a", Locale.getDefault())
                    } else {
                        SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
                    }
                    Text(
                        stringResource(R.string.tasks_due_short, dueFmt.format(dueDate)),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (!task.isDone && task.dueAt < System.currentTimeMillis())
                            MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (task.recurrence != "NONE") {
                    val recLabel = when (Recurrence.fromName(task.recurrence)) {
                        Recurrence.DAILY -> stringResource(R.string.tasks_repeat_daily)
                        Recurrence.WEEKLY -> stringResource(R.string.tasks_repeat_weekly)
                        Recurrence.MONTHLY -> stringResource(R.string.tasks_repeat_monthly)
                        Recurrence.ANNUAL -> stringResource(R.string.tasks_repeat_annually)
                        else -> task.recurrence
                    }
                    Text(
                        stringResource(R.string.tasks_repeats_label, recLabel),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                // Round 17: show list chip if task belongs to a list
                if (!task.listName.isNullOrBlank()) {
                    val listColor = com.charles.pocketassistant.data.lists.ListColors.colorForList(task.listName)
                    Card(
                        modifier = Modifier.padding(top = 2.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = listColor.copy(alpha = 0.2f)
                        ),
                        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
                    ) {
                        Text(
                            task.listName,
                            style = MaterialTheme.typography.labelSmall,
                            color = listColor,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskEmptyState(tab: String) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(Modifier.height(32.dp))
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Outlined.TaskAlt,
                contentDescription = null,
                modifier = Modifier.size(28.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            // Round-3c defect F: wording matches the new observeToday
            // (overdue included). Today is no longer "nothing due today",
            // so the old "No tasks for today" copy would misdescribe a
            // genuinely empty list.
            when (tab) {
                stringResource(R.string.tasks_tab_today) -> stringResource(R.string.tasks_empty_today_title)
                stringResource(R.string.tasks_tab_upcoming) -> stringResource(R.string.tasks_empty_upcoming_title)
                stringResource(R.string.tasks_tab_done) -> stringResource(R.string.tasks_empty_done_title)
                else -> stringResource(R.string.tasks_empty_title)
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            when (tab) {
                stringResource(R.string.tasks_tab_today) -> stringResource(R.string.tasks_empty_today_subtitle)
                stringResource(R.string.tasks_tab_done) -> stringResource(R.string.tasks_empty_done_subtitle)
                else -> stringResource(R.string.tasks_empty_subtitle)
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
