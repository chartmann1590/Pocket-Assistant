package com.charles.pocketassistant.ui.importexport

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.FileDownload
import androidx.compose.material.icons.outlined.FileUpload
import androidx.compose.material3.Button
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile
import com.charles.pocketassistant.R
import com.charles.pocketassistant.data.port.ImportFormatException
import com.charles.pocketassistant.data.port.ImportResult
import com.charles.pocketassistant.data.port.TaskCsvFormat
import com.charles.pocketassistant.data.port.TaskIcsFormat
import com.charles.pocketassistant.data.port.TaskJsonFormat
import com.charles.pocketassistant.data.port.SplenDoImporter
import com.charles.pocketassistant.data.repository.TaskRepository
import com.charles.pocketassistant.ui.ImportExportViewModel
import kotlinx.coroutines.launch

/**
 * SAF-based import/export screen for JSON, ICS, and CSV formats.
 * Uses CreateDocument/OpenDocument to avoid storage permissions.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportExportScreen(
    viewModel: ImportExportViewModel,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val repository = viewModel.repository
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isLoading by remember { mutableStateOf(false) }

    // JSON export launcher
    val jsonExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isLoading = true
                try {
                    val tasks = repository.getAll()
                    val json = TaskJsonFormat.export(tasks)
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(json.toByteArray())
                    }
                    statusMessage = context.getString(R.string.impexp_exported_json, tasks.size)
                } catch (e: Exception) {
                    statusMessage = context.getString(R.string.impexp_export_failed, e.message.orEmpty())
                } finally {
                    isLoading = false
                }
            }
        }
    }

    // ICS export launcher
    val icsExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/calendar")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isLoading = true
                try {
                    val tasks = repository.getAll()
                    val ics = TaskIcsFormat.export(tasks)
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(ics.toByteArray())
                    }
                    statusMessage = context.getString(R.string.impexp_exported_ics, tasks.size)
                } catch (e: Exception) {
                    statusMessage = context.getString(R.string.impexp_export_failed, e.message.orEmpty())
                } finally {
                    isLoading = false
                }
            }
        }
    }

    // CSV export launcher
    val csvExportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/csv")
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isLoading = true
                try {
                    val tasks = repository.getAll()
                    val csv = TaskCsvFormat.export(tasks)
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(csv.toByteArray())
                    }
                    statusMessage = context.getString(R.string.impexp_exported_csv, tasks.size)
                } catch (e: Exception) {
                    statusMessage = context.getString(R.string.impexp_export_failed, e.message.orEmpty())
                } finally {
                    isLoading = false
                }
            }
        }
    }

    // JSON import launcher
    val jsonImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isLoading = true
                try {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw ImportFormatException(context.getString(R.string.impexp_could_not_read_file))
                    val tasks = TaskJsonFormat.parse(text)
                    val result = com.charles.pocketassistant.data.port.TaskImportCommit.commit(repository, tasks)
                    viewModel.scheduleRemindersForImported(result.committed)
                    statusMessage = context.getString(R.string.impexp_imported_tasks, result.imported, result.duplicatesReplaced)
                } catch (e: ImportFormatException) {
                    statusMessage = context.getString(R.string.impexp_import_failed, e.message.orEmpty())
                } catch (e: Exception) {
                    statusMessage = context.getString(R.string.impexp_import_failed, e.message.orEmpty())
                } finally {
                    isLoading = false
                }
            }
        }
    }

    // ICS import launcher
    val icsImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isLoading = true
                try {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw ImportFormatException(context.getString(R.string.impexp_could_not_read_file))
                    val tasks = TaskIcsFormat.parse(text, java.time.ZoneId.systemDefault())
                    val result = com.charles.pocketassistant.data.port.TaskImportCommit.commit(repository, tasks)
                    viewModel.scheduleRemindersForImported(result.committed)
                    statusMessage = context.getString(R.string.impexp_imported_tasks, result.imported, result.duplicatesReplaced)
                } catch (e: ImportFormatException) {
                    statusMessage = context.getString(R.string.impexp_import_failed, e.message.orEmpty())
                } catch (e: Exception) {
                    statusMessage = context.getString(R.string.impexp_import_failed, e.message.orEmpty())
                } finally {
                    isLoading = false
                }
            }
        }
    }

    // CSV import launcher
    val csvImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isLoading = true
                try {
                    val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                        ?: throw ImportFormatException(context.getString(R.string.impexp_could_not_read_file))
                    val tasks = TaskCsvFormat.parse(text)
                    val result = com.charles.pocketassistant.data.port.TaskImportCommit.commit(repository, tasks)
                    viewModel.scheduleRemindersForImported(result.committed)
                    statusMessage = context.getString(R.string.impexp_imported_tasks, result.imported, result.duplicatesReplaced)
                } catch (e: ImportFormatException) {
                    statusMessage = context.getString(R.string.impexp_import_failed, e.message.orEmpty())
                } catch (e: Exception) {
                    statusMessage = context.getString(R.string.impexp_import_failed, e.message.orEmpty())
                } finally {
                    isLoading = false
                }
            }
        }
    }

    // SplenDO .tasksbak import launcher. The importer needs a real file path, so
    // copy the SAF stream into a temp file first.
    val splendoImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            scope.launch {
                isLoading = true
                try {
                    val tmp = java.io.File.createTempFile("splendo-", ".tasksbak")
                    try {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            tmp.outputStream().use { output -> input.copyTo(output) }
                        } ?: throw ImportFormatException(context.getString(R.string.impexp_could_not_read_file))
                        val tasks = SplenDoImporter.importTasks(
                            tmp,
                            java.time.ZoneId.systemDefault(),
                            System.currentTimeMillis()
                        )
                        val result = com.charles.pocketassistant.data.port.TaskImportCommit.commit(repository, tasks)
                        viewModel.scheduleRemindersForImported(result.committed)
                        statusMessage = context.getString(R.string.impexp_imported_tasks, result.imported, result.duplicatesReplaced)
                    } finally {
                        tmp.delete()
                    }
                } catch (e: ImportFormatException) {
                    statusMessage = context.getString(R.string.impexp_import_failed, e.message.orEmpty())
                } catch (e: Exception) {
                    statusMessage = context.getString(R.string.impexp_import_failed, e.message.orEmpty())
                } finally {
                    isLoading = false
                }
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.impexp_title), fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = stringResource(R.string.impexp_cd_back))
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
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Text(
                stringResource(R.string.impexp_subtitle),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )

            // Status message
            statusMessage?.let { msg ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    Text(
                        msg,
                        modifier = Modifier.padding(16.dp),
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }

            // Export section
            Text(
                stringResource(R.string.impexp_export_header),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                stringResource(R.string.impexp_export_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FormatButton(
                title = stringResource(R.string.impexp_export_json_title),
                subtitle = stringResource(R.string.impexp_export_json_subtitle),
                icon = Icons.Outlined.FileDownload,
                enabled = !isLoading,
                onClick = { jsonExportLauncher.launch("tasks-${System.currentTimeMillis()}.json") }
            )

            FormatButton(
                title = stringResource(R.string.impexp_export_ics_title),
                subtitle = stringResource(R.string.impexp_export_ics_subtitle),
                icon = Icons.Outlined.FileDownload,
                enabled = !isLoading,
                onClick = { icsExportLauncher.launch("tasks-${System.currentTimeMillis()}.ics") }
            )

            FormatButton(
                title = stringResource(R.string.impexp_export_csv_title),
                subtitle = stringResource(R.string.impexp_export_csv_subtitle),
                icon = Icons.Outlined.FileDownload,
                enabled = !isLoading,
                onClick = { csvExportLauncher.launch("tasks-${System.currentTimeMillis()}.csv") }
            )

            Spacer(Modifier.height(8.dp))

            // Import section
            Text(
                stringResource(R.string.impexp_import_header),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                stringResource(R.string.impexp_import_desc),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            FormatButton(
                title = stringResource(R.string.impexp_import_json_title),
                subtitle = stringResource(R.string.impexp_import_json_subtitle),
                icon = Icons.Outlined.FileUpload,
                enabled = !isLoading,
                onClick = { jsonImportLauncher.launch(arrayOf("application/json", "text/json", "*/*")) }
            )

            FormatButton(
                title = stringResource(R.string.impexp_import_ics_title),
                subtitle = stringResource(R.string.impexp_import_ics_subtitle),
                icon = Icons.Outlined.FileUpload,
                enabled = !isLoading,
                onClick = { icsImportLauncher.launch(arrayOf("text/calendar", "*/*")) }
            )

            FormatButton(
                title = stringResource(R.string.impexp_import_csv_title),
                subtitle = stringResource(R.string.impexp_import_csv_subtitle),
                icon = Icons.Outlined.FileUpload,
                enabled = !isLoading,
                onClick = { csvImportLauncher.launch(arrayOf("text/csv", "text/comma-separated-values", "*/*")) }
            )

            FormatButton(
                title = stringResource(R.string.impexp_import_splendo_title),
                subtitle = stringResource(R.string.impexp_import_splendo_subtitle),
                icon = Icons.Outlined.FileUpload,
                enabled = !isLoading,
                onClick = { splendoImportLauncher.launch(arrayOf("*/*")) }
            )

            Spacer(Modifier.height(8.dp))

            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                )
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        stringResource(R.string.impexp_format_notes_header),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.impexp_format_notes_body),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
    }
}

@Composable
private fun FormatButton(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    enabled: Boolean,
    onClick: () -> Unit
) {
    Card(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}