package com.charles.pocketassistant.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Event
import androidx.compose.material.icons.outlined.Inbox
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalUriHandler
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.navigation.NavHostController
import com.charles.pocketassistant.R
import com.charles.pocketassistant.data.db.entity.ItemEntity
import com.charles.pocketassistant.ui.HomeViewModel
import com.charles.pocketassistant.ui.ImportViewModel
import com.charles.pocketassistant.ui.components.ProcessingSheet
import com.charles.pocketassistant.ui.components.UpdateBanner
import com.charles.pocketassistant.ui.theme.LocalExtendedColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    nav: NavHostController,
    importViewModel: ImportViewModel,
    homeViewModel: HomeViewModel = hiltViewModel()
) {
    val items by homeViewModel.items.collectAsState()
    val summaries by homeViewModel.summaries.collectAsState()
    val priorityScores by homeViewModel.priorityScores.collectAsState()
    val processing by importViewModel.processing.collectAsState()
    val searchQuery by homeViewModel.searchQuery.collectAsState()
    val searchResults by homeViewModel.searchResults.collectAsState()
    val updateAvailable by homeViewModel.updateAvailable.collectAsState()
    val uriHandler = LocalUriHandler.current
    var selectedFilter by remember { mutableStateOf("All") }
    val displayItems = searchResults ?: when (selectedFilter) {
        "Bills" -> items.filter { it.classification == "bill" }
        "Messages" -> items.filter { it.classification == "message" }
        "Appointments" -> items.filter { it.classification == "appointment" }
        "Notes" -> items.filter { it.classification == "note" }
        else -> items
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(stringResource(R.string.app_name), fontWeight = FontWeight.Bold)
                        Text(
                            stringResource(R.string.home_subtitle),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                actions = {
                    if (com.charles.pocketassistant.BuildConfig.ADS_ENABLED) {
                        IconButton(onClick = { nav.navigate("rewards") }) {
                            Icon(Icons.Outlined.Star, contentDescription = stringResource(R.string.home_content_desc_rewards))
                        }
                    }
                    IconButton(onClick = { nav.navigate("tasks") }) {
                        Icon(Icons.Outlined.TaskAlt, contentDescription = stringResource(R.string.home_content_desc_tasks))
                    }
                    IconButton(onClick = { nav.navigate("calendar") }) {
                        Icon(Icons.Outlined.Event, contentDescription = stringResource(R.string.home_content_desc_calendar))
                    }
                    IconButton(onClick = { nav.navigate("assistant") }) {
                        Icon(Icons.Outlined.ChatBubbleOutline, contentDescription = stringResource(R.string.home_content_desc_assistant))
                    }
                    IconButton(onClick = { nav.navigate("settings") }) {
                        Icon(Icons.Outlined.Settings, contentDescription = stringResource(R.string.home_content_desc_settings))
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { nav.navigate("import") },
                containerColor = MaterialTheme.colorScheme.primary
            ) {
                Icon(Icons.Default.Add, contentDescription = stringResource(R.string.home_content_desc_quick_add), tint = MaterialTheme.colorScheme.onPrimary)
            }
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding),
            contentPadding = PaddingValues(bottom = 80.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            updateAvailable?.let { available ->
                item {
                    UpdateBanner(
                        release = available.release,
                        onDownload = {
                            val url = available.release.apkAssetUrl.ifBlank { available.release.htmlUrl }
                            if (url.isNotBlank()) uriHandler.openUri(url)
                        },
                        onDismiss = { homeViewModel.dismissUpdate() },
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    )
                }
            }

            // Search bar
            item {
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { homeViewModel.setSearchQuery(it) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    placeholder = { Text(stringResource(R.string.home_search_placeholder)) },
                    leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null, modifier = Modifier.size(20.dp)) },
                    trailingIcon = {
                        if (searchQuery.isNotBlank()) {
                            IconButton(onClick = { homeViewModel.clearSearch() }) {
                                Icon(Icons.Outlined.Clear, contentDescription = stringResource(R.string.home_content_desc_clear_search), modifier = Modifier.size(20.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f),
                        unfocusedBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { /* search is live */ }),
                    textStyle = MaterialTheme.typography.bodyMedium
                )
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        if (searchQuery.isNotBlank()) stringResource(R.string.home_search_results) else stringResource(R.string.home_recent_items),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        stringResource(R.string.home_item_count, displayItems.size),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            item {
                val filters = listOf(
                    stringResource(R.string.home_filter_all),
                    stringResource(R.string.home_filter_bills),
                    stringResource(R.string.home_filter_messages),
                    stringResource(R.string.home_filter_appointments),
                    stringResource(R.string.home_filter_notes)
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(filters) { label ->
                        FilterChip(
                            selected = selectedFilter == label,
                            onClick = { selectedFilter = label },
                            label = { Text(label, style = MaterialTheme.typography.labelLarge) },
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer
                            )
                        )
                    }
                }
            }

            if (displayItems.isEmpty()) {
                item {
                    EmptyState(
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 32.dp)
                    )
                }
            } else {
                items(displayItems, key = { it.id }) { item ->
                    ItemCard(
                        item = item,
                        summary = summaries[item.id],
                        priorityScore = priorityScores[item.id],
                        onClick = { nav.navigate("detail/${item.id}") },
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp)
                    )
                }
            }
        }
    }

    if (processing.running || processing.message.isNotBlank()) {
        ModalBottomSheet(
            onDismissRequest = {
                if (processing.running) importViewModel.cancelProcessing()
            }
        ) {
            ProcessingSheet(
                ocrProgress = processing.ocrProgress,
                aiProgress = processing.aiProgress,
                mode = processing.modeUsed,
                onCancel = importViewModel::cancelProcessing
            )
            if (processing.message.isNotBlank()) {
                Text(
                    processing.message,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

@Composable
private fun ItemCard(item: ItemEntity, summary: String? = null, priorityScore: Float? = null, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val ext = LocalExtendedColors.current
    val classColor = when (item.classification) {
        "bill" -> ext.bill
        "message" -> ext.message
        "appointment" -> ext.appointment
        "note" -> ext.note
        else -> MaterialTheme.colorScheme.outline
    }

    Card(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(classColor)
                    )
                    Text(
                        item.classification?.replaceFirstChar { it.uppercase() } ?: stringResource(R.string.home_classification_unknown),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = classColor
                    )
                    if (priorityScore != null && priorityScore > 0.5f) {
                        val urgencyLabel = if (priorityScore > 0.7f) stringResource(R.string.home_urgency_urgent) else stringResource(R.string.home_urgency_high)
                        val urgencyColor = if (priorityScore > 0.7f) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.tertiary
                        Text(
                            urgencyLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = urgencyColor,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(urgencyColor.copy(alpha = 0.12f))
                                .padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Text(
                    formatRelativeTime(item.createdAt),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                (summary?.takeIf { it.isNotBlank() } ?: item.rawText.take(160)).replace('\n', ' '),
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (!item.sourceApp.isNullOrBlank()) {
                Text(
                    stringResource(R.string.home_via_source, item.sourceApp.orEmpty()),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun EmptyState(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Outlined.Inbox,
                contentDescription = null,
                modifier = Modifier.size(32.dp),
                tint = MaterialTheme.colorScheme.primary
            )
        }
        Text(
            stringResource(R.string.home_empty_title),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            stringResource(R.string.home_empty_message),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 32.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}

@Composable
private fun formatRelativeTime(millis: Long): String {
    val now = System.currentTimeMillis()
    val diff = now - millis
    return when {
        diff < 60_000 -> stringResource(R.string.home_time_just_now)
        diff < 3_600_000 -> stringResource(R.string.home_time_minutes_ago, diff / 60_000)
        diff < 86_400_000 -> stringResource(R.string.home_time_hours_ago, diff / 3_600_000)
        diff < 172_800_000 -> stringResource(R.string.home_time_yesterday)
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(millis))
    }
}
