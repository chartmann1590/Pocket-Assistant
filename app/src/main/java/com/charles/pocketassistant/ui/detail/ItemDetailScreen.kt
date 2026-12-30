package com.charles.pocketassistant.ui.detail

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.AccessTime
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.LocationOn
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.People
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Business
import androidx.compose.material.icons.outlined.DocumentScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import coil.compose.AsyncImage
import com.charles.pocketassistant.R
import com.charles.pocketassistant.domain.model.AiExtractionResult
import com.charles.pocketassistant.ui.ItemDetailViewModel
import com.charles.pocketassistant.ui.components.SimpleInput
import com.charles.pocketassistant.ui.theme.LocalExtendedColors
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ItemDetailScreen(
    nav: NavHostController,
    itemId: String,
    vm: ItemDetailViewModel = hiltViewModel()
) {
    val item by vm.observeItem(itemId).collectAsState(initial = null)
    val latestResult by vm.observeLatestResult(itemId).collectAsState(initial = null)
    val rerunning by vm.rerunning.collectAsState()
    val calendarStatus by vm.calendarStatus.collectAsState()
    val deleted by vm.deleted.collectAsState()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val permissionDeniedMessage = stringResource(R.string.item_calendar_permission_denied)
    val followUpLabel = stringResource(R.string.item_follow_up)
    val pocketReminderLabel = stringResource(R.string.item_pocket_assistant_reminder)
    var pendingCalendarAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(deleted) {
        if (deleted) nav.popBackStack()
    }

    val calendarPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions.values.all { it }
        if (granted) {
            pendingCalendarAction?.invoke()
        } else {
            scope.launch { snackbarHostState.showSnackbar(permissionDeniedMessage) }
        }
        pendingCalendarAction = null
    }

    fun requestCalendarThen(action: () -> Unit) {
        if (vm.hasCalendarPermission()) {
            action()
        } else {
            pendingCalendarAction = action
            calendarPermissionLauncher.launch(
                arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
            )
        }
    }

    LaunchedEffect(calendarStatus) {
        if (calendarStatus.isNotBlank()) {
            snackbarHostState.showSnackbar(calendarStatus)
            vm.clearCalendarStatus()
        }
    }

    val parsedResult = remember(latestResult?.extractedJson) {
        latestResult?.extractedJson?.let {
            runCatching {
                Json { ignoreUnknownKeys = true }.decodeFromString(AiExtractionResult.serializer(), it)
            }.getOrNull()
        }
    }
    var showRawText by rememberSaveable { mutableStateOf(false) }
    var editMode by rememberSaveable { mutableStateOf(false) }
    var editedSummary by rememberSaveable(latestResult?.summary) { mutableStateOf(latestResult?.summary.orEmpty()) }
    var editedJson by rememberSaveable(latestResult?.extractedJson) { mutableStateOf(latestResult?.extractedJson.orEmpty()) }
    val ext = LocalExtendedColors.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.item_detail_title), fontWeight = FontWeight.Bold)
                        item?.classification?.let { cls ->
                            Text(
                                cls.replaceFirstChar { it.uppercase() },
                                style = MaterialTheme.typography.bodySmall,
                                color = when (cls) {
                                    "bill" -> ext.bill
                                    "message" -> ext.message
                                    "appointment" -> ext.appointment
                                    "note" -> ext.note
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { nav.popBackStack() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.item_back))
                    }
                },
                actions = {
                    IconButton(onClick = { showDeleteConfirm = true }) {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.item_delete_item),
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            if (item == null) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Text(stringResource(R.string.item_loading), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                return@Column
            }

            val itemValue = item ?: return@Column
            val resultValue = parsedResult

            if (!itemValue.localUri.isNullOrBlank() && itemValue.type != "pdf") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp)
                ) {
                    AsyncImage(
                        model = itemValue.localUri,
                        contentDescription = null,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                    )
                }
            } else if (!itemValue.localUri.isNullOrBlank()) {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.DocumentScanner, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column {
                            Text(stringResource(R.string.item_imported_file), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                itemValue.localUri.orEmpty().substringAfterLast('/'),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            // AI Summary
            SectionCard(
                icon = Icons.Outlined.Psychology,
                title = stringResource(R.string.item_ai_summary),
                iconTint = MaterialTheme.colorScheme.primary
            ) {
                if (editMode) {
                    SimpleInput(
                        label = stringResource(R.string.item_summary_label),
                        value = editedSummary,
                        onValue = { editedSummary = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = false
                    )
                } else {
                    Text(
                        resultValue?.summary ?: latestResult?.summary.orEmpty().ifBlank { stringResource(R.string.item_no_ai_result_yet) },
                        style = MaterialTheme.typography.bodyLarge
                    )
                }
            }

            // Raw OCR text
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showRawText = !showRawText },
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.DocumentScanner, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                            Text(stringResource(R.string.item_raw_ocr_text), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                        }
                        Icon(
                            if (showRawText) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        if (showRawText) itemValue.rawText else itemValue.rawText.take(200).replace('\n', ' ') + if (itemValue.rawText.length > 200) "..." else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Extracted entities
            if (resultValue?.entities != null) {
                SectionCard(
                    icon = Icons.Outlined.People,
                    title = stringResource(R.string.item_extracted_entities),
                    iconTint = MaterialTheme.colorScheme.secondary
                ) {
                    EntityRow(Icons.Outlined.People, stringResource(R.string.item_entities_people), resultValue.entities.people)
                    EntityRow(Icons.Outlined.Business, stringResource(R.string.item_entities_organizations), resultValue.entities.organizations)
                    EntityRow(Icons.Outlined.Payments, stringResource(R.string.item_entities_amounts), resultValue.entities.amounts)
                    EntityRow(Icons.Outlined.CalendarMonth, stringResource(R.string.item_entities_dates), resultValue.entities.dates)
                    EntityRow(Icons.Outlined.AccessTime, stringResource(R.string.item_entities_times), resultValue.entities.times)
                    EntityRow(Icons.Outlined.LocationOn, stringResource(R.string.item_entities_locations), resultValue.entities.locations)
                }
            }

            // Extracted tasks
            SectionCard(
                icon = Icons.Outlined.Add,
                title = stringResource(R.string.item_extracted_tasks),
                iconTint = ext.success
            ) {
                if (resultValue?.tasks.isNullOrEmpty()) {
                    Text(
                        stringResource(R.string.item_no_task_suggestions),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    resultValue?.tasks?.forEach { task ->
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            )
                        ) {
                            Row(
                                modifier = Modifier.padding(12.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        task.title.ifBlank { stringResource(R.string.item_untitled_task) },
                                        fontWeight = FontWeight.Medium,
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    if (task.details.isNotBlank()) {
                                        Text(task.details, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (task.dueDate.isNotBlank()) {
                                        Text(stringResource(R.string.item_due_label, task.dueDate), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                                FilledTonalButton(
                                    onClick = { vm.addTaskFromExtraction(itemId, task.title.ifBlank { latestResult?.summary ?: followUpLabel }, task.details) },
                                    contentPadding = ButtonDefaults.ContentPadding
                                ) {
                                    Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(stringResource(R.string.item_add), style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }
                    }
                }
            }

            // Suggested actions
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f))
            ) {
                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.item_suggested_next_steps), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    SuggestedActionText(result = resultValue)
                }
            }

            // Action buttons
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = {
                            val defaultTitle = resultValue?.tasks?.firstOrNull()?.title
                                ?: resultValue?.appointmentInfo?.title
                                ?: latestResult?.summary
                                ?: followUpLabel
                            vm.addTaskFromExtraction(itemId, defaultTitle, latestResult?.summary)
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.item_add_task))
                    }
                    Button(
                        onClick = {
                            val title = resultValue?.appointmentInfo?.title
                                ?: resultValue?.billInfo?.vendor
                                ?: latestResult?.summary
                                ?: pocketReminderLabel
                            vm.createReminder(itemId, title, System.currentTimeMillis() + 60L * 60L * 1000L)
                        },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Outlined.NotificationsActive, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.item_reminder))
                    }
                }
                // Add to Calendar — shows for bills and appointments
                if (resultValue?.classification == "bill" || resultValue?.classification == "appointment") {
                    Button(
                        onClick = {
                            requestCalendarThen {
                                if (resultValue.classification == "bill") {
                                    vm.addBillToCalendar(resultValue)
                                } else {
                                    vm.addAppointmentToCalendar(resultValue)
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiary
                        )
                    ) {
                        Icon(Icons.Outlined.CalendarMonth, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (resultValue.classification == "bill") stringResource(R.string.item_add_due_date_to_calendar)
                            else stringResource(R.string.item_add_to_calendar)
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        onClick = { vm.rerunLocal(itemId, itemValue.rawText, itemValue.type) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        enabled = !rerunning
                    ) {
                        if (rerunning) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (rerunning) stringResource(R.string.item_running) else stringResource(R.string.item_rerun_local))
                    }
                    OutlinedButton(
                        onClick = { vm.sendToOllama(itemId, itemValue.rawText, itemValue.type) },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        enabled = !rerunning
                    ) {
                        if (rerunning) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Outlined.Cloud, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.item_ollama))
                    }
                }
                if (editMode) {
                    SimpleInput(
                        label = stringResource(R.string.item_edited_extraction_json),
                        value = editedJson,
                        onValue = { editedJson = it },
                        modifier = Modifier.fillMaxWidth(),
                        singleLine = false
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                vm.saveEditedResult(itemId, editedSummary, editedJson, latestResult?.modelName ?: "edited")
                                editMode = false
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(stringResource(R.string.item_save_edits)) }
                        OutlinedButton(
                            onClick = { editMode = false },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) { Text(stringResource(R.string.item_cancel)) }
                    }
                } else {
                    OutlinedButton(
                        onClick = { editMode = true },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Outlined.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.item_edit_results))
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }

    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.item_delete_confirm_title)) },
            text = { Text(stringResource(R.string.item_delete_confirm_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConfirm = false
                        vm.deleteItem(itemId)
                    },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                ) { Text(stringResource(R.string.item_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text(stringResource(R.string.item_cancel)) }
            }
        )
    }
}

@Composable
private fun SectionCard(
    icon: ImageVector,
    title: String,
    iconTint: androidx.compose.ui.graphics.Color,
    content: @Composable () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(iconTint.copy(alpha = 0.1f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = iconTint, modifier = Modifier.size(18.dp))
                }
                Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            }
            content()
        }
    }
}

@Composable
private fun EntityRow(icon: ImageVector, label: String, values: List<String>) {
    if (values.isEmpty()) return
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top,
        modifier = Modifier.padding(vertical = 2.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column {
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(values.joinToString(", "), style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
private fun SuggestedActionText(result: AiExtractionResult?) {
    Text(
        when (result?.classification) {
            "bill" -> stringResource(R.string.item_suggested_bill)
            "appointment" -> stringResource(R.string.item_suggested_appointment)
            "message" -> stringResource(R.string.item_suggested_message)
            else -> stringResource(R.string.item_suggested_default)
        },
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurface
    )
}
