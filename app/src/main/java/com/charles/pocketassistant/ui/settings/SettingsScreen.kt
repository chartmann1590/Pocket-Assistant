package com.charles.pocketassistant.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.BorderStroke
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Science
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import android.webkit.WebView
import android.webkit.WebViewClient
import com.charles.pocketassistant.R
import com.charles.pocketassistant.ai.local.ModelConfig
import com.charles.pocketassistant.ai.prompt.PromptFactory
import com.charles.pocketassistant.alarm.AlarmPresentation
import com.charles.pocketassistant.ui.SettingsViewModel
import com.charles.pocketassistant.ui.UpdateCheckUiState
import com.charles.pocketassistant.ui.components.SimpleInput

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(nav: NavHostController, vm: SettingsViewModel = hiltViewModel()) {
    val state by vm.state.collectAsState()
    val testMessage by vm.testMessage.collectAsState()
    val updateCheckState by vm.updateCheckState.collectAsState()
    val uriHandler = LocalUriHandler.current
    var showSponsorModal by remember { mutableStateOf(false) }
    // Round-3b defect 5: tappable permission rows + refresh on return.
    val context = LocalContext.current
    // Exact alarms request (API 31+): ACTION_REQUEST_SCHEDULE_EXACT_ALARM.
    val exactAlarmLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { vm.onPermissionScreenReturned() }
    // Notification permission (API 33+): POST_NOTIFICATIONS runtime request.
    val notificationsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { vm.onPermissionScreenReturned() }
    val selectedProfile = state.availableModels.firstOrNull { it.id == state.selectedLocalModelId } ?: ModelConfig.defaultProfile
    val modes = listOf(stringResource(R.string.settings_mode_local), stringResource(R.string.settings_mode_ollama), stringResource(R.string.settings_mode_auto))
    val selectedModeIndex = when (state.aiMode) {
        "LOCAL" -> 0
        "OLLAMA" -> 1
        else -> 2
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text(stringResource(R.string.settings_title), fontWeight = FontWeight.Bold) })
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // AI Mode
            SettingsSection(icon = Icons.Outlined.Tune, title = stringResource(R.string.settings_section_ai_mode), iconTint = MaterialTheme.colorScheme.primary) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { index, label ->
                        SegmentedButton(
                            selected = selectedModeIndex == index,
                            onClick = {
                                when (index) {
                                    0 -> vm.setLocal()
                                    1 -> vm.setOllama()
                                    2 -> vm.setAuto()
                                }
                            },
                            shape = SegmentedButtonDefaults.itemShape(index = index, count = modes.size)
                        ) {
                            Text(label)
                        }
                    }
                }
                Text(
                    when (selectedModeIndex) {
                        0 -> stringResource(R.string.settings_mode_local_desc)
                        1 -> stringResource(R.string.settings_mode_ollama_desc)
                        else -> stringResource(R.string.settings_mode_auto_desc)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Local Model
            SettingsSection(icon = Icons.Outlined.Psychology, title = stringResource(R.string.settings_section_local_model), iconTint = MaterialTheme.colorScheme.tertiary) {
                state.availableModels.forEach { profile ->
                    val isSelected = state.selectedLocalModelId == profile.id
                    Card(
                        onClick = { vm.selectLocalModel(profile.id) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                        ),
                        border = if (isSelected) BorderStroke(1.dp, MaterialTheme.colorScheme.primary)
                        else null
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(profile.displayName, fontWeight = FontWeight.Medium, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    stringResource(if (profile.tierLabelResId != 0) profile.tierLabelResId else R.string.model_tier_lightweight) + " - " + ModelConfig.formatSize(profile),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isSelected) {
                                Text(stringResource(R.string.settings_selected), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column {
                        Text(stringResource(R.string.settings_status_label, stringResource(if (state.localModelInstalled) R.string.settings_installed else R.string.settings_not_installed)), style = MaterialTheme.typography.bodySmall)
                        if (state.localModelVersion.isNotBlank()) {
                            Text(stringResource(R.string.settings_version_label, state.localModelVersion), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(stringResource(R.string.settings_storage_used, state.localModelStorageMb), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }

                if (state.localModelDownloadInProgress || state.localModelDownloadProgress > 0) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        LinearProgressIndicator(
                            progress = { (state.localModelDownloadProgress / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(4.dp))
                        )
                        Text(stringResource(R.string.settings_progress_percent, state.localModelDownloadProgress), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                }
                if (state.localModelDownloadMessage.isNotBlank()) {
                    val displayMessage = if (state.localModelDownloadMessageResId != 0) {
                        stringResource(state.localModelDownloadMessageResId, state.localModelDownloadMessage)
                    } else {
                        state.localModelDownloadMessage
                    }
                    Text(displayMessage, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    val localizedTierLabel = if (selectedProfile.tierLabelResId != 0) {
                        stringResource(selectedProfile.tierLabelResId)
                    } else {
                        selectedProfile.tierLabel
                    }
                    Text(
                        ModelConfig.installSummary(selectedProfile, localizedTierLabel),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        onClick = vm::redownloadModel,
                        enabled = !state.localModelDownloadInProgress,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(if (state.localModelDownloadInProgress) stringResource(R.string.settings_downloading) else stringResource(R.string.settings_download))
                    }
                    OutlinedButton(
                        onClick = vm::deleteModel,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Icon(Icons.Outlined.Delete, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_delete))
                    }
                }

                SimpleInput(
                    label = stringResource(R.string.settings_hf_token_label),
                    value = state.modelDownloadAuthToken,
                    onValue = vm::updateModelDownloadAuthToken,
                    modifier = Modifier.fillMaxWidth(),
                    isSecret = true,
                    supportingText = if (selectedProfile.requiresAuthToken) stringResource(R.string.settings_hf_token_required, selectedProfile.displayName) else stringResource(R.string.settings_optional)
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { uriHandler.openUri(selectedProfile.repoUrl) }, shape = RoundedCornerShape(10.dp)) {
                        Text(stringResource(R.string.settings_model_page), style = MaterialTheme.typography.labelMedium)
                    }
                    OutlinedButton(onClick = { uriHandler.openUri("https://huggingface.co/settings/tokens") }, shape = RoundedCornerShape(10.dp)) {
                        Text(stringResource(R.string.settings_token_settings), style = MaterialTheme.typography.labelMedium)
                    }
                }
                FilledTonalButton(
                    onClick = vm::runLocalModelSelfTest,
                    enabled = state.localModelInstalled && !state.localModelSelfTestRunning,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Outlined.Science, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (state.localModelSelfTestRunning) stringResource(R.string.settings_testing) else stringResource(R.string.settings_self_test))
                }
                if (state.localModelSelfTestMessage.isNotBlank()) {
                    Text(state.localModelSelfTestMessage, style = MaterialTheme.typography.bodySmall)
                }
            }

            // Ollama
            SettingsSection(icon = Icons.Outlined.Cloud, title = stringResource(R.string.settings_section_ollama), iconTint = MaterialTheme.colorScheme.secondary) {
                if (state.ollamaModelName.isNotBlank()) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.4f)
                        )
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.Cloud, contentDescription = null, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(20.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.settings_active_model), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(state.ollamaModelName, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }

                SimpleInput(stringResource(R.string.settings_base_url), state.ollamaBaseUrl, vm::updateBaseUrl, Modifier.fillMaxWidth())
                SimpleInput(
                    stringResource(R.string.settings_api_token),
                    state.ollamaApiToken,
                    vm::updateOllamaApiToken,
                    modifier = Modifier.fillMaxWidth(),
                    isSecret = true
                )
                if (state.ollamaModelsLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(4.dp)))
                }
                OutlinedButton(
                    onClick = vm::refreshOllamaModels,
                    enabled = state.ollamaBaseUrl.isNotBlank() && !state.ollamaModelsLoading,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(if (state.ollamaModelsLoading) stringResource(R.string.settings_loading_models) else stringResource(R.string.settings_refresh_models)) }

                if (state.ollamaRemoteModels.isEmpty() && state.ollamaBaseUrl.isNotBlank() && !state.ollamaModelsLoading) {
                    Text(stringResource(R.string.settings_no_models), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                state.ollamaRemoteModels.forEach { name ->
                    Card(
                        onClick = { vm.updateModelName(name) },
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(10.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = if (name == state.ollamaModelName) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                            else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
                        )
                    ) {
                        Row(modifier = Modifier.padding(12.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                            Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                            if (name == state.ollamaModelName) {
                                Text(stringResource(R.string.settings_selected), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.settings_self_signed), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.allowSelfSignedCertificates, onCheckedChange = vm::toggleSelfSigned)
                }
                Button(onClick = vm::testOllama, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp)) {
                    Text(stringResource(R.string.settings_test_connection))
                }
                if (testMessage.isNotBlank()) {
                    Text(testMessage, style = MaterialTheme.typography.bodySmall)
                }
            }

            // Debug
            SettingsSection(icon = Icons.Outlined.Code, title = stringResource(R.string.settings_section_debug), iconTint = MaterialTheme.colorScheme.onSurfaceVariant) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.settings_show_prompt), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.showPromptDebug, onCheckedChange = vm::togglePromptDebug)
                }
                if (state.showPromptDebug) {
                    Text(
                        PromptFactory.general("Invoice from City Power for \$82.40 due April 4."),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f))
                            .padding(10.dp)
                    )
                }
            }

            // Data
            SettingsSection(icon = Icons.Outlined.Storage, title = stringResource(R.string.settings_section_local_data), iconTint = MaterialTheme.colorScheme.error) {
                Text(stringResource(R.string.settings_data_desc), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(onClick = vm::addDemoData, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) {
                        Text(stringResource(R.string.settings_add_demo))
                    }
                    OutlinedButton(
                        onClick = vm::clearLocalData,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) {
                        Text(stringResource(R.string.settings_clear_db))
                    }
                }
                if (state.dataToolsMessage.isNotBlank()) {
                    Text(state.dataToolsMessage, style = MaterialTheme.typography.bodySmall)
                }
            }

            // Privacy
            SettingsSection(icon = Icons.Outlined.Shield, title = stringResource(R.string.settings_section_privacy), iconTint = MaterialTheme.colorScheme.tertiary) {
                PrivacyItem(stringResource(R.string.settings_privacy_1))
                PrivacyItem(stringResource(R.string.settings_privacy_2))
                PrivacyItem(stringResource(R.string.settings_privacy_3))
                PrivacyItem(stringResource(R.string.settings_privacy_4))
            }

            // Round 3: Alarms
            SettingsSection(icon = Icons.Outlined.Alarm, title = stringResource(R.string.settings_section_alarms), iconTint = MaterialTheme.colorScheme.primary) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.settings_enable_alarms), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.alarmEnabled, onCheckedChange = vm::setAlarmsEnabled)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.settings_alarm_sound), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.alarmSoundEnabled, onCheckedChange = vm::setAlarmSoundEnabled)
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(stringResource(R.string.settings_vibrate), style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = state.alarmVibrationEnabled, onCheckedChange = vm::setAlarmVibrateEnabled)
                }
                // Round-3c defect F.7: the snooze stepper gets its own row.
                // Five FilterChips inline in a SpaceBetween Row next to the
                // label clip on narrow screens; label above, chips below.
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.settings_snooze_length), style = MaterialTheme.typography.bodyMedium)
                    // Simple stepper: 5, 10, 15, 20, 30
                    val snoozeOptions = listOf(5, 10, 15, 20, 30)
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(top = 4.dp)
                    ) {
                        snoozeOptions.forEach { mins ->
                            FilterChip(
                                selected = state.alarmSnoozeMinutes == mins,
                                onClick = { vm.setAlarmSnoozeMinutes(mins) },
                                label = { Text("$mins") }
                            )
                        }
                    }
                }
                // Round-3b defect 5: tappable permission rows.
                // Exact alarms (API 31+): ACTION_REQUEST_SCHEDULE_EXACT_ALARM.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    PermissionRow(
                        label = stringResource(R.string.settings_perm_exact_alarms),
                        granted = state.alarmPermissionStatus == "granted",
                        onClick = {
                            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM)
                                .setData(android.net.Uri.fromParts("package", context.packageName, null))
                            exactAlarmLauncher.launch(intent)
                        }
                    )
                }
                // Notifications (API 33+): runtime POST_NOTIFICATIONS request.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    PermissionRow(
                        label = stringResource(R.string.settings_perm_notifications),
                        granted = state.notificationPermissionStatus == "granted",
                        onClick = {
                            notificationsLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
                        }
                    )
                }
                // Full-screen intent (API 34+): ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT.
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                    PermissionRow(
                        label = stringResource(R.string.settings_perm_full_screen),
                        granted = state.fullScreenIntentStatus == "granted",
                        onClick = {
                            val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT)
                                .setData(android.net.Uri.fromParts("package", context.packageName, null))
                            exactAlarmLauncher.launch(intent)
                        }
                    )
                }
                // Round 11: alarms on but notifications disabled means an alarm
                // can ring with no visible UI (heads-up suppressed; FSI can be
                // denied). Warn and offer the direct route to notification settings.
                if (AlarmPresentation.shouldShowAlarmVisibilityWarning(
                        state.alarmEnabled,
                        state.notificationsEnabled
                    )
                ) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
                        )
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                stringResource(R.string.settings_alarm_notifications_warning),
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                stringResource(R.string.settings_alarm_notifications_warning_summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.height(8.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                // Button 1: open notification settings.
                                Button(
                                    onClick = {
                                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .setData(android.net.Uri.fromParts("package", context.packageName, null))
                                        exactAlarmLauncher.launch(intent)
                                    },
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Text(stringResource(R.string.settings_open_notification_settings))
                                }
                                // Button 2 (Round-14): open overlay permission settings,
                                // shown only when notifications denied AND overlay not granted.
                                if (AlarmPresentation.shouldOfferOverlayGrant(
                                        state.notificationsEnabled,
                                        state.overlayPermissionStatus == "granted"
                                    )
                                ) {
                                    Button(
                                        onClick = {
                                            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)
                                                .setData(android.net.Uri.parse("package:${context.packageName}"))
                                            exactAlarmLauncher.launch(intent)
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Text(stringResource(R.string.settings_allow_display_over_apps))
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Updates
            SettingsSection(
                icon = Icons.Outlined.SystemUpdate,
                title = stringResource(R.string.settings_section_updates),
                iconTint = MaterialTheme.colorScheme.primary
            ) {
                val statusText = when (val s = updateCheckState) {
                    UpdateCheckUiState.Idle -> stringResource(R.string.settings_update_idle)
                    UpdateCheckUiState.Checking -> stringResource(R.string.settings_update_checking)
                    UpdateCheckUiState.UpToDate -> stringResource(R.string.settings_update_uptodate)
                    UpdateCheckUiState.Error -> stringResource(R.string.settings_update_error)
                    is UpdateCheckUiState.Available -> stringResource(R.string.settings_update_available, s.release.tag.ifBlank { s.release.name })
                }
                Text(statusText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    FilledTonalButton(
                        onClick = vm::checkForUpdateNow,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        enabled = updateCheckState !is UpdateCheckUiState.Checking
                    ) {
                        Text(stringResource(R.string.settings_check_now))
                    }
                    val available = updateCheckState as? UpdateCheckUiState.Available
                    if (available != null) {
                        Button(
                            onClick = {
                                val url = available.release.apkAssetUrl.ifBlank { available.release.htmlUrl }
                                if (url.isNotBlank()) uriHandler.openUri(url)
                            },
                            modifier = Modifier.weight(1f),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.settings_download))
                        }
                    }
                }
            }

            // About & Support
            SettingsSection(
                icon = Icons.Outlined.Language,
                title = stringResource(R.string.settings_section_about_support),
                iconTint = MaterialTheme.colorScheme.primary
            ) {
                Text(
                    stringResource(R.string.settings_about_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { uriHandler.openUri("https://github.com/chartmann1590/Pocket-Assistant") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.settings_github_repo))
                }
                FilledTonalButton(
                    onClick = { showSponsorModal = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Outlined.Favorite, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.settings_sponsor))
                }
            }

            SettingsSection(
                icon = Icons.Outlined.Language,
                title = stringResource(R.string.settings_section_more_apps),
                iconTint = MaterialTheme.colorScheme.primary
            ) {
                OutlinedButton(
                    onClick = { nav.navigate("more_apps") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.AutoMirrored.Outlined.OpenInNew, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.settings_more_apps))
                }
            }

            SettingsSection(
                icon = Icons.Outlined.Star,
                title = stringResource(R.string.settings_premium_title),
                iconTint = MaterialTheme.colorScheme.primary
            ) {
                Text(
                    stringResource(R.string.settings_premium_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { nav.navigate("premium") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Outlined.Star, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.settings_premium_manage))
                }
            }

            Spacer(Modifier.size(16.dp))
        }
    }

    if (showSponsorModal) {
        AlertDialog(
            onDismissRequest = { showSponsorModal = false },
            title = { Text(stringResource(R.string.settings_sponsor_title, stringResource(R.string.app_name))) },
            text = {
                AndroidView(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(420.dp),
                    factory = { context ->
                        WebView(context).apply {
                            webViewClient = WebViewClient()
                            settings.javaScriptEnabled = true
                            loadUrl("https://buymeacoffee.com/charleshartmann")
                        }
                    },
                    update = { webView ->
                        if (webView.url != "https://buymeacoffee.com/charleshartmann") {
                            webView.loadUrl("https://buymeacoffee.com/charleshartmann")
                        }
                    }
                )
            },
            confirmButton = {
                TextButton(onClick = { showSponsorModal = false }) {
                    Text(stringResource(R.string.settings_close))
                }
            }
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSection(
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
private fun PermissionRow(label: String, granted: Boolean, onClick: () -> Unit) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (granted) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f)
            else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.3f)
        )
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                if (granted) stringResource(R.string.settings_perm_granted) else stringResource(R.string.settings_perm_tap_to_grant),
                style = MaterialTheme.typography.labelMedium,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
            )
        }
    }
}

@Composable
private fun PrivacyItem(text: String) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Box(
            modifier = Modifier
                .padding(top = 6.dp)
                .size(6.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.tertiary)
        )
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}
