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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TasksScreen(nav: NavHostController, vm: TasksViewModel = hiltViewModel()) {
    val today by vm.today.collectAsState()
    val upcoming by vm.upcoming.collectAsState()
    val open by vm.open.collectAsState()
    val done by vm.done.collectAsState()
    var tab by remember { mutableStateOf(0) }
    var newTask by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf(Recurrence.NONE) }
    var showRepeatMenu by remember { mutableStateOf(false) }
    var showDatePicker by remember { mutableStateOf(false) }
    var showTimePicker by remember { mutableStateOf(false) }
    var selectedDate by remember { mutableStateOf(java.time.LocalDate.now()) }
    var selectedHour by remember { mutableStateOf(12) }
    var selectedMinute by remember { mutableStateOf(0) }
    var showFeb29PolicyDialog by remember { mutableStateOf(false) }
    var pendingFeb29Policy by remember { mutableStateOf<Feb29Policy?>(null) }
    val tabs = listOf("Today", "Upcoming", "Done")
    val repeatLabels = mapOf(
        Recurrence.NONE to "Once",
        Recurrence.DAILY to "Daily",
        Recurrence.WEEKLY to "Weekly",
        Recurrence.MONTHLY to "Monthly",
        Recurrence.ANNUAL to "Annually"
    )

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text("Tasks", fontWeight = FontWeight.Bold)
                        val count = when (tab) {
                            0 -> today.ifEmpty { open }.size
                            1 -> upcoming.size
                            else -> done.size
                        }
                        Text(
                            "$count ${tabs[tab].lowercase()} tasks",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    IconButton(onClick = { nav.navigate("import_export") }) {
                        Icon(
                            Icons.Outlined.FileDownload,
                            contentDescription = "Import / Export",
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
                        "Add a new task...",
                        newTask,
                        { newTask = it },
                        Modifier.weight(1f)
                    )
                    Box {
                        IconButton(onClick = { showRepeatMenu = true }) {
                            Icon(
                                Icons.Default.Repeat,
                                contentDescription = "Repeat: ${repeatLabels[repeat]}",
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
                    IconButton(onClick = { showDatePicker = true }) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Pick date",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    IconButton(
                        onClick = {
                            if (newTask.isNotBlank()) {
                                val now = java.time.LocalDateTime.now().withNano(0)
                                val zoneId = java.time.ZoneId.systemDefault().id
                                if (repeat == Recurrence.NONE) {
                                    vm.addManualTask(newTask)
                                } else {
                                    val dueAtLocal = now.format(ISO_SECONDS)
                                    // Check if date is Feb 29 and recurrence is ANNUAL
                                    if (repeat == Recurrence.ANNUAL && selectedDate.monthValue == 2 && selectedDate.dayOfMonth == 29) {
                                        pendingFeb29Policy = Feb29Policy.FEB_28
                                        showFeb29PolicyDialog = true
                                    } else {
                                        vm.addRecurringTask(
                                            title = newTask,
                                            dueAtLocal = dueAtLocal,
                                            timeZone = zoneId,
                                            recurrence = repeat
                                        )
                                    }
                                }
                                newTask = ""
                                repeat = Recurrence.NONE
                            }
                        }
                    ) {
                        Icon(
                            Icons.Default.Add,
                            contentDescription = "Add task",
                            tint = if (newTask.isNotBlank()) MaterialTheme.colorScheme.primary
                            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                        )
                    }
                }
            }

            val list = when (tab) {
                0 -> today.ifEmpty { open }
                1 -> upcoming
                else -> done
            }

            if (list.isEmpty()) {
                TaskEmptyState(tab = tabs[tab])
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(list, key = { it.id }) { task ->
                        TaskCard(
                            task = task,
                            onToggle = { vm.toggle(task) }
                        )
                    }
                    item { Spacer(Modifier.height(16.dp)) }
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
                ) { Text("OK") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showDatePicker = false }) { Text("Cancel") }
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
                ) { Text("OK") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showTimePicker = false }) { Text("Cancel") }
            }
        ) {
            TimePicker(state = timePickerState)
        }
    }

    // Feb-29 policy dialog for ANNUAL recurrence on Feb 29
    if (showFeb29PolicyDialog) {
        DatePickerDialog(
            onDismissRequest = { showFeb29PolicyDialog = false },
            confirmButton = {
                androidx.compose.material3.TextButton(
                    onClick = {
                        val policy = pendingFeb29Policy ?: Feb29Policy.FEB_28
                        val now = java.time.LocalDateTime.now().withNano(0)
                        val zoneId = java.time.ZoneId.systemDefault().id
                        vm.addRecurringTask(
                            title = newTask,
                            dueAtLocal = now.format(ISO_SECONDS),
                            timeZone = zoneId,
                            recurrence = repeat,
                            feb29Policy = policy
                        )
                        newTask = ""
                        repeat = Recurrence.NONE
                        showFeb29PolicyDialog = false
                    }
                ) { Text("OK") }
            },
            dismissButton = {
                androidx.compose.material3.TextButton(onClick = { showFeb29PolicyDialog = false }) { Text("Cancel") }
            }
        ) {
            Column(
                modifier = Modifier.padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    "This task is set for February 29. How should we handle non-leap years?",
                    style = MaterialTheme.typography.bodyMedium
                )
                Feb29Policy.entries.forEach { policy ->
                    androidx.compose.material3.TextButton(
                        onClick = {
                            pendingFeb29Policy = policy
                            showFeb29PolicyDialog = false
                            val now = java.time.LocalDateTime.now().withNano(0)
                            val zoneId = java.time.ZoneId.systemDefault().id
                            vm.addRecurringTask(
                                title = newTask,
                                dueAtLocal = now.format(ISO_SECONDS),
                                timeZone = zoneId,
                                recurrence = repeat,
                                feb29Policy = policy
                            )
                            newTask = ""
                            repeat = Recurrence.NONE
                        }
                    ) {
                        Text(
                            when (policy) {
                                Feb29Policy.FEB_28 -> "Use February 28"
                                Feb29Policy.MAR_1 -> "Use March 1"
                                Feb29Policy.SKIP -> "Skip the year"
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TaskCard(task: TaskEntity, onToggle: () -> Unit) {
    val ext = LocalExtendedColors.current
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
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
                    contentDescription = if (task.isDone) "Mark undone" else "Mark done",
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
                    Text(
                        "Due ${SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(Date(task.dueAt))}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (!task.isDone && task.dueAt < System.currentTimeMillis())
                            MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (task.recurrence != "NONE") {
                    val recLabel = when (Recurrence.fromName(task.recurrence)) {
                        Recurrence.DAILY -> "Daily"
                        Recurrence.WEEKLY -> "Weekly"
                        Recurrence.MONTHLY -> "Monthly"
                        Recurrence.ANNUAL -> "Annually"
                        else -> task.recurrence
                    }
                    Text(
                        "Repeats: $recLabel",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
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
            when (tab) {
                "Today" -> "No tasks for today"
                "Upcoming" -> "No upcoming tasks"
                "Done" -> "No completed tasks"
                else -> "No tasks"
            },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            when (tab) {
                "Done" -> "Completed tasks will appear here."
                else -> "Add tasks manually or let AI extract them from your imports."
            },
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
