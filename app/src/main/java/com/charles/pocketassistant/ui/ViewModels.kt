package com.charles.pocketassistant.ui

import android.app.Activity
import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.charles.pocketassistant.ads.AdManager
import com.charles.pocketassistant.billing.BillingOutcome
import com.charles.pocketassistant.billing.BillingRepository
import com.charles.pocketassistant.billing.EntitlementDecision
import com.charles.pocketassistant.billing.EntitlementKind
import com.charles.pocketassistant.billing.EntitlementManager
import com.charles.pocketassistant.billing.Products
import com.charles.pocketassistant.ai.DirectAnswerEngine
import com.charles.pocketassistant.ai.local.LocalLlmEngine
import com.charles.pocketassistant.ai.local.LocalModelDownloadManager
import com.charles.pocketassistant.ai.local.LocalModelManager
import com.charles.pocketassistant.ai.local.ModelConfig
import com.charles.pocketassistant.ai.local.LocalModelProfile
import com.charles.pocketassistant.ai.routing.AiRouter
import com.charles.pocketassistant.ai.tasks.BulkTaskApplier
import com.charles.pocketassistant.ai.tasks.BulkTaskExecutor
import com.charles.pocketassistant.ai.tasks.BulkTaskPlan
import com.charles.pocketassistant.ai.tasks.BulkTaskPlanParser
import com.charles.pocketassistant.ai.tasks.PlanResult
import com.charles.pocketassistant.ai.tasks.SpanishBulkPlanBuilder
import com.charles.pocketassistant.ai.tasks.TaskSelectorEvaluator
import com.charles.pocketassistant.alarm.AlarmScheduler
import com.charles.pocketassistant.data.datastore.AiMode
import com.charles.pocketassistant.data.datastore.isOllamaConfigured
import com.charles.pocketassistant.data.calendar.CalendarOccurrenceExpander
import com.charles.pocketassistant.data.db.entity.ChatMessageEntity
import com.charles.pocketassistant.data.db.entity.ItemEntity
import com.charles.pocketassistant.data.db.entity.ReminderEntity
import com.charles.pocketassistant.data.db.entity.TaskEntity
import com.charles.pocketassistant.data.recurrence.Feb29Policy
import com.charles.pocketassistant.data.recurrence.Recurrence
import com.charles.pocketassistant.data.recurrence.RecurrenceEngine
import com.charles.pocketassistant.data.repository.AiRepository
import com.charles.pocketassistant.data.repository.ChatRepository
import com.charles.pocketassistant.data.repository.DataMaintenanceRepository
import com.charles.pocketassistant.data.repository.ItemRepository
import com.charles.pocketassistant.data.repository.ModelRepository
import com.charles.pocketassistant.data.repository.OllamaRepositoryImpl
import com.charles.pocketassistant.data.repository.SettingsRepository
import com.charles.pocketassistant.data.repository.TaskRepository
import com.charles.pocketassistant.data.repository.UpdateRepository
import com.charles.pocketassistant.domain.UpdateDecision
import com.charles.pocketassistant.domain.model.AssistantChatResult
import com.charles.pocketassistant.domain.model.AssistantItemReference
import com.charles.pocketassistant.domain.model.StoredAssistantAction
import com.charles.pocketassistant.ocr.OcrEngine
import com.charles.pocketassistant.util.AssistantDateTimeParser
import com.charles.pocketassistant.util.ReminderScheduler
import com.charles.pocketassistant.R
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

enum class OnboardingModeSelection {
    LOCAL,
    OLLAMA,
    BOTH
}

sealed interface UpdateCheckUiState {
    data object Idle : UpdateCheckUiState
    data object Checking : UpdateCheckUiState
    data object UpToDate : UpdateCheckUiState
    data object Error : UpdateCheckUiState
    data class Available(val release: com.charles.pocketassistant.domain.LatestRelease) : UpdateCheckUiState
}

data class OnboardingUiState(
    val selectedMode: OnboardingModeSelection = OnboardingModeSelection.LOCAL,
    val showLocalSetup: Boolean = true,
    val showOllamaSetup: Boolean = false,
    val availableModels: List<LocalModelProfile> = ModelConfig.profiles,
    val selectedLocalModelId: String = ModelConfig.defaultProfile.id,
    val modelName: String = ModelConfig.defaultProfile.displayName,
    val modelSizeMb: Int = ModelConfig.defaultProfile.modelSizeMb,
    val modelDescription: String = ModelConfig.defaultProfile.shortDescription,
    val modelRequiresToken: Boolean = ModelConfig.defaultProfile.requiresAuthToken,
    val modelRepoUrl: String = ModelConfig.defaultProfile.repoUrl,
    val localModelInstalled: Boolean = false,
    val localModelPath: String = "",
    val modelDownloadAuthToken: String = "",
    val downloadInProgress: Boolean = false,
    val downloadProgress: Int = 0,
    val downloadStatusMessage: String = ModelConfig.installSummary(ModelConfig.defaultProfile),
    val ollamaBaseUrl: String = "",
    val ollamaApiToken: String = "",
    val ollamaModelName: String = "",
    val ollamaRemoteModels: List<String> = emptyList(),
    val ollamaModelsLoading: Boolean = false,
    val ollamaTestMessage: String = "",
    val dataToolsMessage: String = "",
    val canFinish: Boolean = false
)

@HiltViewModel
class AppStateViewModel @Inject constructor(
    settingsRepository: SettingsRepository,
    private val localModelManager: LocalModelManager
) : ViewModel() {
    val onboardingComplete = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.charles.pocketassistant.data.datastore.UserSettings())

    init {
        viewModelScope.launch {
            localModelManager.reconcileInstallState()
        }
    }
}

data class ProcessingUiState(
    val running: Boolean = false,
    val ocrProgress: Int = 0,
    val aiProgress: Int = 0,
    val modeUsed: String = "local",
    val message: String = "",
    val currentItemId: String? = null
)

@HiltViewModel
class OnboardingViewModel @Inject constructor(
    app: Application,
    private val settingsRepository: SettingsRepository,
    private val localModelManager: LocalModelManager,
    private val localModelDownloadManager: LocalModelDownloadManager,
    private val ollamaRepositoryImpl: OllamaRepositoryImpl,
    private val dataMaintenanceRepository: DataMaintenanceRepository
) : AndroidViewModel(app) {
    private val _state = MutableStateFlow(OnboardingUiState())
    val state: StateFlow<OnboardingUiState> = _state

    // Must be declared before init — init calls observeSettings() which combines these flows.
    private val ollamaRemoteModelsState = MutableStateFlow<List<String>>(emptyList())
    private val ollamaModelsLoadingState = MutableStateFlow(false)

    init {
        observeSettings()
        observeDownloadState()
    }

    private fun observeSettings() {
        viewModelScope.launch {
            combine(
                settingsRepository.settings,
                ollamaRemoteModelsState,
                ollamaModelsLoadingState
            ) { s, remoteModels, modelsLoading ->
                Triple(s, remoteModels, modelsLoading)
            }.collect { (s, remoteModels, modelsLoading) ->
                val localInstalled = s.localModelInstalled && localModelManager.isModelInstalled()
                val ollamaConfigured = s.isOllamaConfigured()
                val selectedProfile = ModelConfig.profileFor(s.selectedLocalModelId)
                val selectedMode = when (s.aiMode) {
                    AiMode.LOCAL -> OnboardingModeSelection.LOCAL
                    AiMode.OLLAMA -> OnboardingModeSelection.OLLAMA
                    AiMode.AUTO -> OnboardingModeSelection.BOTH
                }
                _state.value = _state.value.copy(
                    selectedMode = selectedMode,
                    showLocalSetup = selectedMode != OnboardingModeSelection.OLLAMA,
                    showOllamaSetup = selectedMode != OnboardingModeSelection.LOCAL,
                    selectedLocalModelId = selectedProfile.id,
                    modelName = selectedProfile.displayName,
                    modelSizeMb = selectedProfile.modelSizeMb,
                    modelDescription = selectedProfile.shortDescription,
                    modelRequiresToken = selectedProfile.requiresAuthToken,
                    modelRepoUrl = selectedProfile.repoUrl,
                    localModelInstalled = localInstalled,
                    localModelPath = if (localInstalled) s.localModelPath else "",
                    modelDownloadAuthToken = s.modelDownloadAuthToken,
                    downloadInProgress = s.localModelDownloadInProgress,
                    downloadStatusMessage = if (s.localModelDownloadMessage.isNotBlank()) {
                        if (s.localModelDownloadMessageResId != 0) {
                            getApplication<android.app.Application>().getString(s.localModelDownloadMessageResId, s.localModelDownloadMessage)
                        } else {
                            // Round 5c defect 3: legacy installs persisted the raw English
                            // "downloaded successfully" string with resId=0.
                            val legacyProfile = ModelConfig.profiles.firstOrNull { profile ->
                                s.localModelDownloadMessage == "${profile.displayName} downloaded successfully."
                            }
                            if (legacyProfile != null) {
                                getApplication<android.app.Application>().getString(
                                    R.string.download_success, legacyProfile.displayName
                                )
                            } else {
                                s.localModelDownloadMessage
                            }
                        }
                    } else {
                        _state.value.downloadStatusMessage
                    },
                    ollamaBaseUrl = s.ollamaBaseUrl,
                    ollamaApiToken = s.ollamaApiToken,
                    ollamaModelName = s.ollamaModelName,
                    ollamaRemoteModels = remoteModels,
                    ollamaModelsLoading = modelsLoading,
                    dataToolsMessage = _state.value.dataToolsMessage,
                    canFinish = when (selectedMode) {
                        OnboardingModeSelection.LOCAL -> localInstalled
                        OnboardingModeSelection.OLLAMA -> ollamaConfigured
                        OnboardingModeSelection.BOTH -> localInstalled || ollamaConfigured
                    }
                )
            }
        }
    }

    fun selectLocalModel(modelId: String) = viewModelScope.launch {
        val current = state.value.selectedLocalModelId
        if (current == modelId) return@launch
        localModelDownloadManager.cancelAndDelete()
        settingsRepository.update { it.copy(selectedLocalModelId = modelId) }
        val selectedProfile = ModelConfig.profileFor(modelId)
        _state.value = _state.value.copy(
            selectedLocalModelId = modelId,
            modelName = selectedProfile.displayName,
            modelSizeMb = selectedProfile.modelSizeMb,
            modelDescription = selectedProfile.shortDescription,
            modelRequiresToken = selectedProfile.requiresAuthToken,
            modelRepoUrl = selectedProfile.repoUrl,
            downloadProgress = 0,
            downloadStatusMessage = ModelConfig.installSummary(selectedProfile, if (selectedProfile.tierLabelResId != 0) getApplication<android.app.Application>().getString(selectedProfile.tierLabelResId) else selectedProfile.tierLabel)
        )
    }

    private fun observeDownloadState() {
        viewModelScope.launch {
            localModelDownloadManager.state.collect { download ->
                _state.value = _state.value.copy(
                    downloadInProgress = download.inProgress,
                    downloadProgress = download.progress,
                    downloadStatusMessage = if (download.message.isNotBlank()) download.message else _state.value.downloadStatusMessage
                )
            }
        }
    }

    fun selectLocalOnly() { _state.value = _state.value.copy(showLocalSetup = true, showOllamaSetup = false) }
    fun selectOllamaOnly() {
        _state.value = _state.value.copy(
            selectedMode = OnboardingModeSelection.OLLAMA,
            showLocalSetup = false,
            showOllamaSetup = true
        )
        viewModelScope.launch { settingsRepository.update { it.copy(aiMode = AiMode.OLLAMA) } }
    }
    fun selectBoth() {
        _state.value = _state.value.copy(
            selectedMode = OnboardingModeSelection.BOTH,
            showLocalSetup = true,
            showOllamaSetup = true
        )
        viewModelScope.launch { settingsRepository.update { it.copy(aiMode = AiMode.AUTO) } }
    }
    fun selectLocalOnlyPersist() = viewModelScope.launch {
        _state.value = _state.value.copy(
            selectedMode = OnboardingModeSelection.LOCAL,
            showLocalSetup = true,
            showOllamaSetup = false
        )
        settingsRepository.update { it.copy(aiMode = AiMode.LOCAL) }
    }

    fun updateBaseUrl(v: String) = viewModelScope.launch { settingsRepository.update { it.copy(ollamaBaseUrl = v) } }
    fun updateOllamaApiToken(v: String) = viewModelScope.launch { settingsRepository.update { it.copy(ollamaApiToken = v.trim()) } }
    fun updateModelName(v: String) = viewModelScope.launch { settingsRepository.update { it.copy(ollamaModelName = v) } }
    fun updateModelDownloadAuthToken(v: String) = viewModelScope.launch {
        settingsRepository.update { it.copy(modelDownloadAuthToken = v.trim()) }
    }

    fun refreshOllamaModels() = viewModelScope.launch {
        val s = settingsRepository.settings.first()
        if (s.ollamaBaseUrl.isBlank()) {
            ollamaRemoteModelsState.value = emptyList()
            return@launch
        }
        ollamaModelsLoadingState.value = true
        val result = ollamaRepositoryImpl.testConnection()
        ollamaModelsLoadingState.value = false
        if (result.isSuccess) {
            val models = result.getOrNull().orEmpty()
            ollamaRemoteModelsState.value = models
            ollamaRepositoryImpl.applyDefaultOllamaModelIfNeeded(models)
        } else {
            ollamaRemoteModelsState.value = emptyList()
        }
    }

    fun testOllama() = viewModelScope.launch {
        val s = settingsRepository.settings.first()
        if (s.ollamaBaseUrl.isBlank()) {
            _state.value = _state.value.copy(ollamaTestMessage = "Enter a base URL first.")
            return@launch
        }
        ollamaModelsLoadingState.value = true
        val result = ollamaRepositoryImpl.testConnection()
        ollamaModelsLoadingState.value = false
        if (result.isSuccess) {
            val models = result.getOrNull().orEmpty()
            ollamaRemoteModelsState.value = models
            ollamaRepositoryImpl.applyDefaultOllamaModelIfNeeded(models)
            _state.value = _state.value.copy(
                ollamaTestMessage = "Connected. Found ${models.size} model(s)."
            )
        } else {
            ollamaRemoteModelsState.value = emptyList()
            _state.value = _state.value.copy(
                ollamaTestMessage = "Connection failed: ${result.exceptionOrNull()?.message}"
            )
        }
    }

    fun downloadModel() {
        if (_state.value.downloadInProgress) return
        if (!localModelManager.hasEnoughStorage()) {
            val selectedProfile = ModelConfig.profileFor(_state.value.selectedLocalModelId)
            _state.value = _state.value.copy(
                downloadStatusMessage = "Not enough free space. Keep at least ${ModelConfig.requiredFreeSpaceBytes(selectedProfile) / (1024L * 1024L)} MB free."
            )
            return
        }
        val selectedProfile = ModelConfig.profileFor(_state.value.selectedLocalModelId)
        if (selectedProfile.requiresAuthToken && _state.value.modelDownloadAuthToken.isBlank()) {
            _state.value = _state.value.copy(
                downloadStatusMessage = "Enter a Hugging Face access token that can download ${selectedProfile.displayName} before starting."
            )
            return
        }
        _state.value = _state.value.copy(
            downloadProgress = 0,
            downloadStatusMessage = "Starting ${selectedProfile.displayName} download..."
        )
        localModelDownloadManager.startOrResume()
    }

    fun finish() = viewModelScope.launch { settingsRepository.update { it.copy(onboardingComplete = true) } }

    fun addDemoData() = viewModelScope.launch {
        _state.value = _state.value.copy(dataToolsMessage = dataMaintenanceRepository.addDemoData())
    }

    fun setupLocalLater() = viewModelScope.launch {
        settingsRepository.update {
            if (it.isOllamaConfigured()) {
                it.copy(onboardingComplete = true, aiMode = AiMode.OLLAMA)
            } else {
                it
            }
        }
    }

    /**
     * Round-4 onboarding skip: complete onboarding with zero AI setup.
     * aiMode stays LOCAL so the assistant is honest about the missing model
     * (it says "Local model is not installed" instead of crashing or spinning).
     */
    fun skipAiSetup() = viewModelScope.launch {
        settingsRepository.update { it.copy(onboardingComplete = true, aiMode = AiMode.LOCAL) }
    }
}

@HiltViewModel
class ImportViewModel @Inject constructor(
    private val itemRepository: ItemRepository,
    private val aiRepository: AiRepository,
    private val ocrEngine: OcrEngine,
    private val notificationHelper: com.charles.pocketassistant.util.NotificationHelper,
    private val barcodeScannerEngine: com.charles.pocketassistant.ml.BarcodeScannerEngine
) : ViewModel() {
    val items = itemRepository.observeItems().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    private val _processing = MutableStateFlow(ProcessingUiState())
    val processing: StateFlow<ProcessingUiState> = _processing
    private val _completedItemId = MutableStateFlow<String?>(null)
    val completedItemId: StateFlow<String?> = _completedItemId
    private var currentImportJob: Job? = null

    fun importText(text: String, sourceApp: String? = null, type: String = "text") {
        startImport {
            processTextImport(text = text, sourceApp = sourceApp, type = type, navigateOnComplete = true)
        }
    }

    fun importUri(uri: Uri, type: String, sourceApp: String? = null) {
        startImport {
            processUriImport(uri = uri, type = type, sourceApp = sourceApp, navigateOnComplete = true)
        }
    }

    fun cancelProcessing() {
        currentImportJob?.cancel()
        currentImportJob = null
        _processing.value = _processing.value.copy(
            running = false,
            message = "Processing cancelled."
        )
    }

    fun consumeCompletedItemNavigation() {
        _completedItemId.value = null
    }

    private fun startImport(block: suspend () -> Unit) {
        currentImportJob?.cancel()
        currentImportJob = viewModelScope.launch {
            runCatching { block() }
                .onFailure {
                    _processing.value = _processing.value.copy(
                        running = false,
                        message = if (it is java.util.concurrent.CancellationException) {
                            "Processing cancelled."
                        } else {
                            "Processing failed: ${it.message.orEmpty()}"
                        }
                    )
                }
        }
    }

    private suspend fun processTextImport(
        text: String,
        sourceApp: String? = null,
        type: String = "text",
        localUri: String? = null,
        thumbnailUri: String? = null,
        navigateOnComplete: Boolean
    ) {
        _processing.value = ProcessingUiState(running = true, ocrProgress = 100, aiProgress = 10, modeUsed = "pending")
        val id = UUID.randomUUID().toString()
        itemRepository.insert(
            ItemEntity(
                id = id,
                type = type,
                sourceApp = sourceApp,
                localUri = localUri,
                thumbnailUri = thumbnailUri,
                rawText = text,
                createdAt = System.currentTimeMillis(),
                classification = null
            )
        )
        _processing.value = _processing.value.copy(aiProgress = 65, currentItemId = id)
        val result = aiRepository.run(id, text, sourceType = type)
        itemRepository.updateClassification(id, result.classification)
        _processing.value = _processing.value.copy(
            running = false,
            aiProgress = 100,
            modeUsed = result.classification,
            message = "",
            currentItemId = id
        )
        notificationHelper.showAiComplete(id, result.summary.ifBlank { "Analysis complete" })
        if (navigateOnComplete) {
            _completedItemId.value = id
        }
    }

    private suspend fun processUriImport(
        uri: Uri,
        type: String,
        sourceApp: String? = null,
        navigateOnComplete: Boolean
    ) {
        _processing.value = ProcessingUiState(running = true, ocrProgress = 15, aiProgress = 0, modeUsed = "pending")
        val raw = ocrEngine.fromUri(uri)
        // Scan for barcodes on image imports (fast, ~50ms)
        val barcodes = if (type == "image" || type == "screenshot") {
            barcodeScannerEngine.scanFromUri(uri)
        } else emptyList()
        if (raw.isBlank() && barcodes.isEmpty()) error("No text or barcodes found.")
        // Prepend barcode data to the text so AI can process it
        val barcodePrefix = if (barcodes.isNotEmpty()) {
            barcodes.joinToString("\n") { b ->
                buildString {
                    append("[Barcode/${b.type.name}: ${b.displayValue}]")
                    b.url?.let { append(" URL: $it") }
                    b.email?.let { append(" Email: $it") }
                    b.phone?.let { append(" Phone: $it") }
                }
            } + "\n\n"
        } else ""
        val combinedText = barcodePrefix + raw
        _processing.value = _processing.value.copy(ocrProgress = 100, aiProgress = 10)
        processTextImport(
            text = combinedText,
            sourceApp = sourceApp,
            type = type,
            localUri = uri.toString(),
            thumbnailUri = uri.toString(),
            navigateOnComplete = navigateOnComplete
        )
    }
}

@HiltViewModel
class HomeViewModel @Inject constructor(
    private val itemRepository: ItemRepository,
    private val aiRepository: AiRepository,
    private val semanticSearchEngine: com.charles.pocketassistant.ml.SemanticSearchEngine,
    private val priorityScorer: com.charles.pocketassistant.ml.PriorityScorer,
    private val updateRepository: UpdateRepository
) : ViewModel() {
    val updateAvailable: StateFlow<UpdateDecision.Available?> = updateRepository.available
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), updateRepository.available.value)

    fun checkForUpdate(force: Boolean = false) {
        viewModelScope.launch {
            runCatching { updateRepository.checkForUpdate(force) }
        }
    }

    fun dismissUpdate() {
        val current = updateRepository.available.value ?: return
        viewModelScope.launch {
            updateRepository.dismiss(current.release.tag)
        }
    }

    val items = itemRepository.observeItems()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _summaries = MutableStateFlow<Map<String, String>>(emptyMap())
    val summaries: StateFlow<Map<String, String>> = _summaries

    private val _priorityScores = MutableStateFlow<Map<String, Float>>(emptyMap())
    val priorityScores: StateFlow<Map<String, Float>> = _priorityScores

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery

    private val _searchResults = MutableStateFlow<List<ItemEntity>?>(null)
    val searchResults: StateFlow<List<ItemEntity>?> = _searchResults

    fun setSearchQuery(query: String) {
        _searchQuery.value = query
        if (query.isBlank()) {
            _searchResults.value = null
        } else {
            viewModelScope.launch {
                // First try semantic search for better relevance
                val allItems = items.value
                if (allItems.isNotEmpty()) {
                    val texts = allItems.map { item ->
                        val summary = _summaries.value[item.id] ?: ""
                        "$summary ${item.rawText.take(200)} ${item.classification ?: ""}"
                    }
                    val ranked = semanticSearchEngine.rankBySimilarity(query, texts, topK = 20)
                    val semanticResults = ranked
                        .filter { it.similarity > 0.05f }
                        .map { allItems[it.index] }
                    if (semanticResults.isNotEmpty()) {
                        _searchResults.value = semanticResults
                        return@launch
                    }
                }
                // Fallback to SQL LIKE search
                itemRepository.search(query).collect { results ->
                    _searchResults.value = results
                }
            }
        }
    }

    fun clearSearch() {
        _searchQuery.value = ""
        _searchResults.value = null
    }

    init {
        checkForUpdate(force = false)
        viewModelScope.launch {
            items.collect { itemList ->
                val results = aiRepository.getRecentResults(200)
                val map = mutableMapOf<String, String>()
                for (r in results) {
                    if (r.itemId !in map && r.summary.isNotBlank() && !r.summary.trimStart().startsWith("{")) {
                        map[r.itemId] = r.summary
                    }
                }
                _summaries.value = map

                // Update semantic search IDF index
                val corpus = itemList.map { item ->
                    val summary = map[item.id] ?: ""
                    "$summary ${item.rawText.take(300)}"
                }
                if (corpus.isNotEmpty()) {
                    semanticSearchEngine.updateIdf(corpus)
                }

                // Score priorities for all items
                val scores = mutableMapOf<String, Float>()
                for (item in itemList) {
                    val summary = map[item.id] ?: item.rawText.take(200)
                    val extractedAmount = Regex("""\$[\d,]+\.?\d*""").find(summary)
                        ?.value?.replace("$", "")?.replace(",", "")?.toDoubleOrNull()
                    val features = com.charles.pocketassistant.ml.ItemFeatures(
                        classification = item.classification ?: "unknown",
                        text = summary,
                        dollarAmount = extractedAmount,
                        createdAtMillis = item.createdAt
                    )
                    scores[item.id] = priorityScorer.score(features).score
                }
                _priorityScores.value = scores
            }
        }
    }
}

data class AssistantMessage(
    val id: String = UUID.randomUUID().toString(),
    val role: String,
    val text: String,
    val createdAt: Long = System.currentTimeMillis(),
    val actions: List<AssistantActionUi> = emptyList(),
    val references: List<AssistantReferenceUi> = emptyList()
)

enum class AssistantActionStatus {
    PROPOSED,
    APPLYING,
    CONFIRMED,
    DISMISSED,
    FAILED
}

data class AssistantActionUi(
    val id: String = UUID.randomUUID().toString(),
    val type: String,
    val title: String,
    val details: String,
    val scheduledForIso: String,
    val scheduledForMillis: Long?,
    val scheduledForLabel: String,
    val confirmationLabel: String,
    val fallbackNote: String,
    val status: AssistantActionStatus = AssistantActionStatus.PROPOSED,
    val feedback: String = ""
)

data class AssistantReferenceUi(
    val itemId: String,
    val label: String
)

data class AssistantThreadUi(
    val id: String,
    val title: String,
    val updatedAt: Long
)

data class AssistantUiState(
    val currentThreadId: String = "",
    val currentThreadTitle: String = "New chat",
    val threads: List<AssistantThreadUi> = emptyList(),
    val messages: List<AssistantMessage> = emptyList(),
    val input: String = "",
    val running: Boolean = false,
    val runningLabel: String = "",
    val error: String = "",
    val smartReplies: List<String> = emptyList()
)

@HiltViewModel
class AssistantViewModel @Inject constructor(
    private val itemRepository: ItemRepository,
    private val taskRepository: TaskRepository,
    private val aiRepository: AiRepository,
    private val chatRepository: ChatRepository,
    private val settingsRepository: SettingsRepository,
    private val localLlmEngine: LocalLlmEngine,
    private val ollamaRepositoryImpl: OllamaRepositoryImpl,
    private val reminderScheduler: ReminderScheduler,
    private val smartReplyEngine: com.charles.pocketassistant.ml.SmartReplyEngine,
    private val directAnswerEngine: DirectAnswerEngine,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {
    companion object {
        // ~6000 chars ≈ ~1500 tokens, leaving room for prompt template + question + response
        const val LOCAL_CONTEXT_CHAR_LIMIT = 6000

        // Round-4: stopwords dropped when extracting the candidate keyword for
        // the bulk prefilter (EN+ES). Keeps the T-list relevant to the request.
        val BULK_STOPWORDS = setOf(
            "the", "and", "for", "with", "that", "this", "from", "into", "your", "have",
            "please", "can", "could", "should", "would", "will", "just", "about", "them",
            "they", "their", "there", "then", "than", "when", "what", "which", "who", "how",
            "all", "every", "each", "some", "any", "task", "tasks", "reminder", "reminders",
            "mark", "complete", "delete", "remove", "move", "shift", "reschedule", "edit",
            "change", "update", "list", "show", "add", "create", "new", "due", "overdue",
            "today", "week", "month", "year", "days", "weeks", "months", "years",
            "el", "la", "los", "las", "un", "una", "unos", "unas", "de", "del", "en", "con",
            "por", "para", "que", "mis", "tus", "sus", "mi", "tu", "su", "y", "o", "a",
            "es", "son", "está", "estan", "marcar", "cumplir", "borrar", "eliminar",
            "mover", "reprogramar", "editar", "cambiar", "actualizar", "listar", "mostrar",
            "crear", "agregar", "añadir", "nuevo", "nueva", "vencido", "vencidos", "hoy",
            "semana", "mes", "año", "dias", "semanas", "meses", "años", "tarea", "tareas",
            "recordatorio", "recordatorios", "favor", "puedes", "podrías"
        )

        // 4c defect 6: gate regexes for bulk-task intent detection.
        // Verb: word-boundary alternation with common inflections (EN + ES).
        // Round-4d: added "events" to group noun; added "corre" (ES move verb);
        // added "lista" (ES list verb); excluded questions/help/chat via
        // QUESTION_PATTERN below.
        val BULK_VERB_PATTERN = Regex(
            "\\b(complete[sd]?|mark(?:s|ed)?|finish(?:es|ed)?|delet(?:e|es|ed)|remov(?:e|es|ed?)" +
                "|mov(?:e|es|ed|er)|shift(?:ed)?|reschedul(?:e|es|ed)|postpon(?:e|es|ed)" +
                "|edit[s]?|chang(?:e|es|ed)|updat(?:e|es|ed)|list[sed]?|show(?:s|ing|n)?" +
                "|add(?:s|ed)?|creat(?:e|es|ed)|cancel[l]?|archiv(?:e|es|ed)|snooz(?:e|es|ed)" +
                "|reopen(?:s|ed)?|uncomplet(?:e|es|ed)|unmark|untick" +
                "|tick|completa[r]?|marc[aá]?[ar]?|borr[aá]?[ar]?|elimin[aá]?[ar]?" +
                "|mov[aá]?[er]?|reprograma[r]?|edita[r]?|cambi[aá]?[ar]?|actualiza[r]?" +
                "|mostr[aá]?[ar]?|crea[r]?|agreg[aá]?[ar]?|a[ñn]ad(?:e|ir)" +
                "|termina[r]?|cancela[r]?|archiva[r]?|aplaza[r]?|tacha[r]?|posterga[r]?" +
                "|reabre?r?|reabiert[oa]?s?|desmarc[aá]?[ar]?|desmarca[r]?" +
                "|quitar|quita|poner|pon|corre[r]?|lista[r]?|mueve[n]?|mu[eé]strame)\\b",
            RegexOption.IGNORE_CASE
        )
        // Group: quantifier + noun (up to 3 words between) OR bare plural noun.
        // Round-4d: added "events" and "eventos" to group nouns.
        // Round 5: quantified groups (all/every/todas/...) may use a SINGULAR
        // noun ("all overdue task" is rare but "borra la primera tarea" and
        // "marca todas las tareas vencidas" both need singular support);
        // bare nouns (no quantifier) stay plural-only so "create a task for
        // tomorrow" and "uncomplete the R4RingTest task" remain out of the
        // bulk path (BulkTaskGateTest.missesSingleTaskCommand).
        val BULK_GROUP_PATTERN = Regex(
            "\\b(all|every|each|las|los|todas?|todos?|cada" +
                "|primera?|segund[ao]?|tercer[ao]?|[uú]ltim[ao]?)\\b(?:\\s+\\S{1,24}){0,3}?\\s*" +
                "\\b(tasks?|tareas?|reminders?|recordatorios?|events?|eventos?)\\b" +
                "|\\b(tasks|tareas|reminders|recordatorios|events|eventos)\\b",
            RegexOption.IGNORE_CASE
        )
        // Round-4d: questions, help requests, and ordinary chat are NOT bulk.
        // Excluded: "how do I...", "show me how...", "can you...", "I need to..."
        val QUESTION_PATTERN = Regex(
            "\\b(how|why|what|when|where|who|can\\s+you|could\\s+you|should\\s+I|" +
                "show\\s+me\\s+how|I\\s+need\\s+to|I\\s+want\\s+to|tell\\s+me)\\b",
            RegexOption.IGNORE_CASE
        )

        /**
         * Pure bulk-intent gate (4c defect 6): a bulk verb regex, a quantifier+noun
         * or bare-noun regex, and a position check that the verb precedes the group
         * cue, so "the tasks are all done" and "what tasks should I complete" stay
         * out while inflected EN/ES bulk commands pass.
         *
         * Round-4d: questions and help requests are explicitly excluded via
         * QUESTION_PATTERN so "how do I add tasks?", "show me how tasks work",
         * "can you edit tasks here?", and "I need to change how I think about
         * tasks" do not trigger the bulk path.
         */
        fun isBulkTaskIntent(question: String): Boolean {
            if (QUESTION_PATTERN.containsMatchIn(question)) return false
            val verbMatch = BULK_VERB_PATTERN.find(question) ?: return false
            val groupMatch = BULK_GROUP_PATTERN.find(question) ?: return false
            return verbMatch.range.first < groupMatch.range.first
        }

        /**
         * Round-4l: "show all overdue tasks" and "show me all overdue tasks" are
         * list-READ requests, not help questions, even though they contain the
         * "show me" help idiom. When the instruction starts with a list/show verb
         * and names a task group, keep it in the bulk path so the DB answers it
         * instead of the model enumerating candidate rows (the 4l digit-soup bug).
         *
         * Pure function: verb must start the (trimmed) instruction and a group
         * cue must be present. "Show me how to list tasks" stays a question
         * because the group cue ("tasks") must still appear but the leading
         * verb check requires the verb at the very start — "show me how to"
         * passes the verb check, so we also require that the text between the
         * verb and the group cue is NOT a how-to/help idiom.
         */
        // Round 5 (bilingual): list-READ verbs EN + ES. Spanish "lista/muestra/
        // mostrar/enumera" start a list read like English "list/show/display".
        val LIST_READ_PATTERN = Regex(
            "^(?:list|show|display|enumerate|give me|what are|what's|what is" +
                "|lista|mostrar|muestra|mu[eé]strame|enumera)\\b",
            RegexOption.IGNORE_CASE
        )
        val HELP_IDIOM_PATTERN = Regex(
            "\\b(how\\s+to|how\\s+do|do\\s+i|should\\s+i|why|when\\s+should|can\\s+you\\s+help)\\b",
            RegexOption.IGNORE_CASE
        )

        /**
         * True when [question] is a pure list/show read of task groups ("list all
         * overdue tasks", "show me every task due today", "what are my overdue
         * tasks?"). Help idioms and questions keep their normal Q&A route.
         */
        fun isListReadRequest(question: String): Boolean {
            if (HELP_IDIOM_PATTERN.containsMatchIn(question)) return false
            if (QUESTION_PATTERN.containsMatchIn(question) &&
                !LIST_READ_PATTERN.containsMatchIn(question.trim())
            ) return false
            if (!LIST_READ_PATTERN.containsMatchIn(question.trim())) return false
            return BULK_GROUP_PATTERN.containsMatchIn(question)
        }

        /**
         * Round-4l: derive the most specific list selector the instruction text
         * supports. "list all overdue tasks" -> overdue; "show tasks due today" ->
         * today; "list tasks due this week" -> this_week; a keyword-only list
         * request ("show me cafe tasks") -> open + keyword via text match. Null
         * when nothing list-shaped is derivable. Pure function so unit tests can
         * assert it without a ViewModel instance.
         */
        internal fun deriveListSelector(question: String): com.charles.pocketassistant.ai.tasks.Selector? {
            val lower = question.lowercase()
            // Date-window form first ("tasks due 2027-06-20 to 2027-06-27").
            val window = Regex("(\\d{4}-\\d{2}-\\d{2})\\s*(?:to|-)\\s*(\\d{4}-\\d{2}-\\d{2})").find(lower)
            if (window != null) {
                return com.charles.pocketassistant.ai.tasks.Selector("${window.groupValues[1]}..${window.groupValues[2]}")
            }
            if (Regex("\\boverdue\\b|\\bvencid[oa]s?\\b").containsMatchIn(lower)) {
                return com.charles.pocketassistant.ai.tasks.Selector("overdue")
            }
            if (Regex("\\btoday\\b|\\bhoy\\b").containsMatchIn(lower)) {
                return com.charles.pocketassistant.ai.tasks.Selector("today")
            }
            if (Regex("\\bthis week\\b|\\besta semana\\b").containsMatchIn(lower)) {
                return com.charles.pocketassistant.ai.tasks.Selector("this_week")
            }
            if (Regex("\\bno date\\b|\\bsin fecha\\b").containsMatchIn(lower)) {
                return com.charles.pocketassistant.ai.tasks.Selector("no_date")
            }
            if (Regex("\\bdone\\b|\\bcompleted\\b|\\bhechos?\\b|\\bcompletad[oa]s?\\b").containsMatchIn(lower)) {
                return com.charles.pocketassistant.ai.tasks.Selector("done")
            }
            // Keyword-only list: pick the content words as a text filter on open tasks.
            val keywords = lower.split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.length > 2 && it !in BULK_STOPWORDS }
            if (keywords.isNotEmpty()) {
                return com.charles.pocketassistant.ai.tasks.Selector("open", keywords.joinToString(" "))
            }
            // Last resort: everything open.
            return com.charles.pocketassistant.ai.tasks.Selector("open")
        }

        /**
         * Card body for a bulk preview: the executor's resolved summary followed by
         * the per-task change lines, capped so the card stays readable (overflow is
         * counted). Round 4c fix for the blind preview card; Round 4r removed the
         * model's reply from the card entirely. Pure function so unit tests can
         * assert it.
         */
        internal fun bulkPreviewCardText(
            reply: String,
            summary: String,
            resolvedOps: List<BulkTaskExecutor.ResolvedOp>
        ): String {
            val sb = StringBuilder()
            // Round-4m defect 3: the resolved summary leads the card.
            // Round-4r: the model's reply is dropped from the card entirely —
            // the executor's resolved summary is the only source of truth shown
            // to the user (a model reply with a count can disagree with the
            // resolved count, as seen on device: "Marking 2 R4Zebra tasks done."
            // vs 3 resolved).
            val resolvedLine = summary.ifBlank { "Here is what I would change:" }
            sb.append(resolvedLine)
            val cap = 12
            if (resolvedOps.isNotEmpty()) {
                sb.append('\n')
                resolvedOps.take(cap).forEachIndexed { index, op ->
                    sb.append(index + 1).append(". ")
                    sb.append(op.changes.joinToString("; "))
                    sb.append('\n')
                }
                if (resolvedOps.size > cap) {
                    sb.append("… and ").append(resolvedOps.size - cap).append(" more.\n")
                }
                sb.append("Confirm to apply, or ignore to discard.")
            } else {
                sb.append("Confirm to apply.")
            }
            return sb.toString().trimEnd()
        }

        /**
         * Round 6 Part 0: Overload that accepts a [BulkStrings] provider for
         * localized rendering. The [summary] is already localized by the caller
         * (via [BulkTaskExecutor.localizedSummaryFor]); this overload only
         * changes the frame strings.
         */
        internal fun bulkPreviewCardText(
            reply: String,
            summary: String,
            resolvedOps: List<BulkTaskExecutor.ResolvedOp>,
            strings: com.charles.pocketassistant.ai.tasks.BulkStrings
        ): String {
            val sb = StringBuilder()
            val resolvedLine = summary.ifBlank { strings.cardDefaultHeader() }
            sb.append(resolvedLine)
            val cap = 12
            if (resolvedOps.isNotEmpty()) {
                sb.append('\n')
                resolvedOps.take(cap).forEachIndexed { index, op ->
                    sb.append(index + 1).append(". ")
                    sb.append(op.changes.joinToString("; "))
                    sb.append('\n')
                }
                if (resolvedOps.size > cap) {
                    sb.append(strings.cardAndMore(resolvedOps.size - cap))
                    sb.append('\n')
                }
                sb.append(strings.cardConfirmOrIgnore())
            } else {
                sb.append(strings.cardConfirmApply())
            }
            return sb.toString().trimEnd()
        }

        /**
         * Q&A guard (round-4m defect 2): a mutation-shaped request that falls
         * through to the Q&A path must never be allowed to claim the change
         * happened. Returns an extra rule to append to the Q&A prompt when the
         * user text names a mutation verb but is not phrased as a pure question.
         * The rule tells the model to say nothing was changed instead of
         * hallucinating success. Pure function so unit tests can assert it.
         */
        fun qaMutationGuardSuffix(userText: String): String? {
            val mutationPattern = Regex(
                """(?i)\b(mark(?:ing|ed)?|complete[ds]?|delete[ds]?|done|finish(?:ed)?|reopen(?:ed)?|uncomplet(?:e|es|ed)|unmark)\b""",
            )
            val questionPattern = Regex("""(?i)\b(how|what|why|when|where|who|which)\b""")
            if (!mutationPattern.containsMatchIn(userText)) return null
            if (questionPattern.containsMatchIn(userText)) return null
            return "\n\nSAFETY RULE: This message looks like a task-change request, but no " +
                "change was applied. Do NOT claim you marked, completed, deleted, or " +
                "reopened anything. Say plainly that nothing was changed and the user " +
                "should rephrase the request so the assistant can apply it."
        }

        /**
         * Round-4m defect 2: post-check for Q&A replies to mutation-shaped
         * requests. The Q&A path has no ability to change tasks, so a reply
         * claiming a change happened is a hallucination. Returns the reply
         * unchanged when the request is not mutation-shaped or the reply does
         * not claim success; otherwise replaces it with an honest message.
         * Pure function so unit tests can assert it.
         */
        fun qaMutationGuardResult(userText: String, reply: String): String {
            if (qaMutationGuardSuffix(userText) == null) return reply
            val claimsSuccess = Regex(
                """(?i)\b(i(?:'ve| have)?\s+(?:marked|completed|deleted|reopened|finished|unmarked)|done|completed|marked|deleted|reopened|finished|unmarked)\b""",
            ).containsMatchIn(reply)
            val claimsNoChange = Regex("""(?i)(nothing\s+(?:was|were)\s+changed|not\s+chang|did\s*n't\s+change|cannot\s+change|can't\s+change|nothing\s+has\s+been|no\s+change\s+was)""")
                .containsMatchIn(reply)
            if (!claimsSuccess || claimsNoChange) return reply
            return "No change was applied — this request did not go through the task-change " +
                "path, so nothing was marked, completed, deleted, or reopened. Please rephrase " +
                "it (for example \"reopen all R4Zebra tasks\") and I will try again."
        }

        // Round-4m defect 1: action persistence helpers live in the companion so
        // the id round-trip (persist -> reload -> Undo lookup) is unit-testable
        // without constructing a ViewModel. The instance methods delegate here.
        private val actionJson = Json { ignoreUnknownKeys = true }

        internal fun serializeActions(actions: List<AssistantActionUi>): String =
            actionJson.encodeToString(
                ListSerializer(StoredAssistantAction.serializer()),
                actions.map {
                    StoredAssistantAction(
                        // Round-4m defect 1: persist the stable action id so the
                        // reloaded action keeps the id Undo lookups were keyed on.
                        id = it.id,
                        type = it.type,
                        title = it.title,
                        details = it.details,
                        scheduledForIso = it.scheduledForIso,
                        confirmationLabel = it.confirmationLabel,
                        fallbackNote = it.fallbackNote,
                        status = it.status.name,
                        feedback = it.feedback
                    )
                }
            )

        internal fun deserializeActions(actionsJson: String): List<AssistantActionUi> =
            runCatching {
                actionJson.decodeFromString(
                    ListSerializer(StoredAssistantAction.serializer()),
                    actionsJson.ifBlank { "[]" }
                )
            }.getOrDefault(emptyList()).map { stored ->
                val status = runCatching { AssistantActionStatus.valueOf(stored.status.ifBlank { "PROPOSED" }) }
                    .getOrDefault(AssistantActionStatus.PROPOSED)
                val scheduledMillis = AssistantDateTimeParser.parseToEpochMillis(stored.scheduledForIso)
                AssistantActionUi(
                    // Round-4m defect 1: restore the stable action id when it was
                    // persisted. Undo lookups key off this id, so a reloaded action
                    // must keep the id it had when the snapshot was taken. Blank
                    // (legacy rows or a dropped id) gets a fresh UUID.
                    id = stored.id.ifBlank { java.util.UUID.randomUUID().toString() },
                    type = stored.type,
                    title = stored.title,
                    details = stored.details,
                    scheduledForIso = stored.scheduledForIso,
                    scheduledForMillis = scheduledMillis,
                    scheduledForLabel = AssistantDateTimeParser.formatForDisplay(scheduledMillis),
                    confirmationLabel = stored.confirmationLabel.ifBlank {
                        if (stored.type == "create_reminder") "Add reminder" else "Add task"
                    },
                    fallbackNote = stored.fallbackNote,
                    status = status,
                    feedback = stored.feedback
                )
            }
    }

    private val _state = MutableStateFlow(AssistantUiState())
    val state: StateFlow<AssistantUiState> = _state
    private val router = AiRouter()
    private val assistantJson = Json { ignoreUnknownKeys = true }
    private var activeThreadMessagesJob: Job? = null

    init {
        viewModelScope.launch {
            chatRepository.pruneEmptyThreads()
            observeThreads()
            val thread = chatRepository.getLatestOrCreate()
            openThread(thread.id)
        }
    }

    fun updateInput(value: String) {
        _state.value = _state.value.copy(input = value)
    }

    fun startNewThread() = viewModelScope.launch {
        val thread = chatRepository.createThread()
        openThread(thread.id)
    }

    fun openThread(threadId: String) {
        if (threadId.isBlank()) return
        if (_state.value.currentThreadId == threadId && activeThreadMessagesJob != null) return
        activeThreadMessagesJob?.cancel()
        _state.value = _state.value.copy(
            currentThreadId = threadId,
            currentThreadTitle = "New chat",
            messages = listOf(introMessage()),
            input = "",
            running = false,
            runningLabel = "",
            error = ""
        )
        activeThreadMessagesJob = viewModelScope.launch {
            chatRepository.observeMessages(threadId).collect { messages ->
                val persisted = messages.map(::mapPersistedMessage)
                val fallbackMessages = stripIntroMessages(_state.value.messages)
                _state.value = _state.value.copy(
                    currentThreadId = threadId,
                    currentThreadTitle = _state.value.threads.firstOrNull { it.id == threadId }?.title ?: "New chat",
                    messages = when {
                        persisted.isNotEmpty() -> persisted
                        fallbackMessages.isNotEmpty() && _state.value.currentThreadId == threadId -> fallbackMessages
                        else -> listOf(introMessage())
                    }
                )
            }
        }
    }

    fun send() {
        val question = _state.value.input.trim()
        if (question.isBlank() || _state.value.running) return
        viewModelScope.launch {
            val threadId = currentThreadId()
            val userCreatedAt = System.currentTimeMillis()
            val optimisticUserMessage = AssistantMessage(
                id = "local-user-$userCreatedAt",
                role = "user",
                text = question,
                createdAt = userCreatedAt
            )
            _state.value = _state.value.copy(
                messages = stripIntroMessages(_state.value.messages) + optimisticUserMessage,
                running = true,
                error = "",
                input = ""
            )
            chatRepository.saveMessage(
                threadId = threadId,
                role = "user",
                text = question,
                createdAt = userCreatedAt
            )
            // Round-4 Part 2: bulk task-op instructions go through the grounded
            // engine (LocalLlmEngine -> BulkTaskPlanParser -> preview -> card).
            // Intercept BEFORE the normal RAG/router path so ordinary Q&A is
            // untouched and bulk ops never auto-execute.
            if (isBulkTaskIntent(question)) {
                val bulkHandled = handleBulkTaskIntent(question, threadId, userCreatedAt)
                if (bulkHandled) {
                    generateSmartReplies()
                    return@launch
                }
            }
            val recentItems = itemRepository.getRecent(50)
            val threadHistory = chatRepository.getRecentMessages(threadId, 8)
            val tasks = taskRepository.getOpen(50)
            val reminders = taskRepository.getUpcomingReminders()
            val aiResults = aiRepository.getRecentResults(200)
            val aiResultMap = mutableMapOf<String, com.charles.pocketassistant.data.db.entity.AiResultEntity>()
            for (r in aiResults) {
                if (r.itemId !in aiResultMap) aiResultMap[r.itemId] = r
            }

            // Update IDF for semantic search with current item corpus
            directAnswerEngine.updateSearchIndex(recentItems, aiResultMap)

            // RAG-style retrieval: semantic + keyword search finds the RIGHT items
            val relevantItems = directAnswerEngine.findRelevantItems(question, recentItems, aiResultMap)
            Log.d("AssistantVM", "RAG: found ${relevantItems.size} relevant items" +
                (relevantItems.firstOrNull()?.let { " (top: ${it.item.classification} score=${it.relevanceScore})" } ?: ""))

            // Build structured context the LLM can actually use (even a 0.6B model)
            val historyPairs = threadHistory.map { it.role to it.text }
            val fullContext = directAnswerEngine.buildStructuredContext(
                question = question,
                relevantItems = relevantItems,
                allItems = recentItems,
                aiResults = aiResultMap,
                tasks = tasks,
                reminders = reminders,
                threadHistory = historyPairs
            )

            val settings = settingsRepository.settings.first()
            val localAvailable = localLlmEngine.isAvailable()
            val ollamaConfigured = settings.isOllamaConfigured()
            val decision = router.decide(
                selectedMode = settings.aiMode,
                localAvailable = localAvailable,
                ollamaConfigured = ollamaConfigured
            )
            Log.d("AssistantVM", "Routing: mode=${settings.aiMode} local=$localAvailable ollamaConfigured=$ollamaConfigured → ${decision.mode} (${decision.reason})")
            // Local models have small context windows (~4K tokens); cap context to fit.
            val context = if (decision.mode == AiMode.LOCAL) fullContext.take(LOCAL_CONTEXT_CHAR_LIMIT) else fullContext
            val localContext = fullContext.take(LOCAL_CONTEXT_CHAR_LIMIT)
            _state.value = _state.value.copy(
                runningLabel = when {
                    decision.mode == AiMode.LOCAL -> "Assistant is thinking with local AI..."
                    decision.mode == AiMode.OLLAMA -> "Assistant is thinking with Ollama..."
                    else -> "Assistant is thinking..."
                }
            )
            val shouldAllowActions = shouldAllowActionSuggestions(question)
            // Only allow Ollama fallback when the user has explicitly selected AUTO mode
            val allowOllamaFallback = settings.aiMode == AiMode.AUTO && ollamaConfigured
            var response = when (decision.mode) {
                AiMode.LOCAL -> tryLocalWithOllamaFallback(question, context, fullContext, shouldAllowActions, allowOllamaFallback)
                AiMode.OLLAMA -> when {
                    settings.aiMode == AiMode.AUTO && localAvailable ->
                        tryOllamaWithLocalFallback(question, context, localContext, shouldAllowActions)
                    else -> ollamaRepositoryImpl.answerQuestionStructured(question, context, shouldAllowActions)
                        .getOrElse { AssistantChatResult(reply = "Ollama request failed: ${it.message.orEmpty()}") }
                }
                else -> tryLocalWithOllamaFallback(question, context, fullContext, shouldAllowActions, allowOllamaFallback)
            }

            // The LLM ALWAYS runs first — it gets structured context from RAG retrieval
            // so even the 0.6B local model has the right data to work with.
            // The direct answer fallback ONLY fires when the LLM genuinely fails.
            Log.d("AssistantVM", "LLM responded (${response.reply.length} chars): ${response.reply.take(100)}")
            // Round-4m defect 2: never let a Q&A reply claim a task change
            // happened when the request fell through to Q&A.
            response = qaMutationGuardResult(question, response)
            val llmProducedAnswer = !isLowQualityResponse(response) && !isGenericApology(response.reply)
            if (!llmProducedAnswer) {
                Log.d("AssistantVM", "LLM response insufficient, augmenting with structured data fallback")
                val directAnswer = directAnswerEngine.tryDirectAnswer(question, relevantItems, tasks, reminders)
                if (directAnswer != null) {
                    Log.d("AssistantVM", "Direct answer used as safety net: ${directAnswer.reply.take(80)}")
                    response = response.copy(reply = directAnswer.reply)
                }
            }
            var assistantActions = response.actions.mapNotNull { suggestion ->
                if (!shouldAllowActions) {
                    null
                } else {
                    val normalizedType = normalizeAssistantActionType(question, suggestion.type, suggestion.scheduledFor)
                    val scheduledMillis = AssistantDateTimeParser.parseToEpochMillis(suggestion.scheduledFor)
                    AssistantActionUi(
                        type = normalizedType,
                        title = suggestion.title,
                        details = suggestion.details,
                        scheduledForIso = suggestion.scheduledFor,
                        scheduledForMillis = scheduledMillis,
                        scheduledForLabel = AssistantDateTimeParser.formatForDisplay(scheduledMillis),
                        confirmationLabel = suggestion.confirmationLabel.ifBlank {
                            if (normalizedType == "create_reminder") "Add reminder" else "Add task"
                        },
                        fallbackNote = suggestion.fallbackNote
                    )
                }
            }
            // If the user explicitly asked to create something but the model didn't
            // return actions (common with small local models), extract an action from
            // the question and the model's reply.
            if (shouldAllowActions && assistantActions.isEmpty()) {
                val fallbackAction = extractFallbackAction(question, response.reply)
                if (fallbackAction != null) {
                    assistantActions = listOf(fallbackAction)
                }
            }
            // Auto-execute actions when the user explicitly asked to create/add something.
            var replyText = response.reply.ifBlank { "I did not have a usable answer." }
            if (shouldAllowActions && assistantActions.isNotEmpty()) {
                val executed = autoExecuteActions(assistantActions)
                assistantActions = executed
                replyText = buildAutoExecuteReply(executed)
            }
            val assistantReferences = resolveAssistantReferences(
                responseReferences = response.references,
                question = question,
                reply = response.reply,
                recentItems = recentItems,
                relevantItems = relevantItems
            )
            val optimisticAssistantMessage = AssistantMessage(
                id = "local-assistant-${System.currentTimeMillis()}",
                role = "assistant",
                text = replyText,
                createdAt = System.currentTimeMillis(),
                actions = assistantActions,
                references = assistantReferences
            )
            _state.value = _state.value.copy(
                messages = stripIntroMessages(_state.value.messages) + optimisticAssistantMessage,
                running = false,
                runningLabel = ""
            )
            chatRepository.saveMessage(
                threadId = threadId,
                role = "assistant",
                text = optimisticAssistantMessage.text,
                createdAt = optimisticAssistantMessage.createdAt,
                actionsJson = serializeActions(assistantActions),
                referencesJson = serializeReferences(assistantReferences)
            )
            generateSmartReplies()
        }
    }

    private fun generateSmartReplies() {
        viewModelScope.launch {
            val messages = _state.value.messages.takeLast(6)
            if (messages.isEmpty()) return@launch
            val chatMessages = messages.map { msg ->
                com.charles.pocketassistant.ml.SmartReplyEngine.ChatMessage(
                    text = msg.text,
                    timestampMillis = msg.createdAt,
                    isLocalUser = msg.role == "user"
                )
            }
            val suggestions = smartReplyEngine.suggestReplies(chatMessages)
            _state.value = _state.value.copy(smartReplies = suggestions)
        }
    }

    fun useSmartReply(reply: String) {
        _state.value = _state.value.copy(input = reply, smartReplies = emptyList())
    }

    // ---------------------------------------------------------------------
    // Round-4 Part 2: bulk task operations (grounded, preview-first)
    // ---------------------------------------------------------------------

    private fun isBulkTaskIntent(question: String): Boolean {
        // 4c defect 6: the old exact-phrase lists missed inflected verbs
        // ("marca todas las tareas" — only "marcar" was listed) and quantifier
        // groups ("list all overdue tasks" — no cue matched). Now: a verb regex,
        // a quantifier+noun or bare-noun regex, and a position check that the
        // verb precedes the group cue so "the tasks are all done" and
        // "what tasks should I complete" stay out. Logic lives in the companion
        // so it is unit-testable without a ViewModel.
        return Companion.isBulkTaskIntent(question)
    }

    /**
     * Returns true when the bulk path fully handled [question] (answer posted or
     * preview card proposed). Returns false when the engine is unavailable or
     * produced nothing usable — the caller then falls through to the normal path.
     * Parse/preview failures are honest replies: NOTHING changes in the DB.
     */
    private suspend fun handleBulkTaskIntent(
        question: String,
        threadId: String,
        userCreatedAt: Long
    ): Boolean {
        if (!localLlmEngine.isAvailable()) {
            // Part C: no local model must say so, not silently fall through to Q&A.
            postBulkReply(question, threadId, userCreatedAt,
                "Local AI is not installed. Go to Settings → AI to download a model, then try again.")
            return true
        }
        val allTasks = taskRepository.getAll()
        // Defect 1 (round-4b): create must work on an empty DB — don't bail out.
        // Only bail if there are no tasks AND the intent is not a create.
        val allowCreate = Regex("\\b(add|create|new task|crear|agregar|añadir|crea|añade)\\b").containsMatchIn(question.lowercase())
        if (allTasks.isEmpty() && !allowCreate) {
            postBulkReply(question, threadId, userCreatedAt,
                "No tasks yet. Ask me to create one, or add a task from the home screen.")
            return true
        }
        // Round-4l: pure list/show reads ("list all overdue tasks") are answered
        // straight from the DB. The model never enumerates rows (the 4l digit-soup
        // bug: it tried to echo 116 due dates and burned 97s of context).
        if (Companion.isListReadRequest(question)) {
            val listReply = answerListReadFromDb(question, allTasks)
            postBulkReply(question, threadId, userCreatedAt, listReply)
            return true
        }
        // Keyword extraction for the candidate prefilter: drop stopwords.
        val keyword = question.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length > 2 && it !in BULK_STOPWORDS }
            .joinToString(" ")
        val candidates = TaskSelectorEvaluator.prefilter(allTasks, keyword, 60)
        val candidateText = TaskSelectorEvaluator.renderCandidates(candidates)
        // Round 5c defect 1: KNOWN Spanish bulk shapes are resolved
        // deterministically, WITHOUT a model call. The on-device model mangles
        // exactly these shapes under the es prompt (the device test returned the
        // garbled reply "Marcando las R4ZebrabrasasR4tascomohechasla" with zero
        // ops), so the builder owns them end-to-end. Anything it does not know
        // falls through to the model path below, untouched.
        val deterministic = SpanishBulkPlanBuilder.buildOrNull(question)
        if (deterministic != null) {
            val valid = BulkTaskPlanParser.validate(deterministic)
            if (valid is PlanResult.Valid) {
                val nowMillis = System.currentTimeMillis()
                val zone = TimeZone.getDefault().id
                val previewed = BulkTaskExecutor.preview(
                    valid.plan, allTasks, candidates, nowMillis, zone, question
                )
                if (previewed.isFailure) {
                    postBulkReply(question, threadId, userCreatedAt,
                        previewed.exceptionOrNull()?.message
                            ?: "Could not resolve the tasks. Nothing was changed.")
                    return true
                }
                val resolved = previewed.getOrThrow()
                // List-only deterministic plans: answer from the DB, no card.
                if (valid.plan.ops.all { it.verb == "list" }) {
                    val ids = resolved.ops.flatMap { it.targetIds }.toSet()
                    val targets = allTasks.filter { it.id in ids }.sortedBy { it.id }
                    postBulkReply(question, threadId, userCreatedAt,
                        BulkTaskExecutor.listAnswer(targets).ifBlank { "No matching tasks." })
                    return true
                }
                proposeBulkPreview(question, threadId, userCreatedAt, resolved)
                return true
            }
            // Builder produced a plan but validation rejected it: honest failure,
            // never the garbled model text.
            postBulkReply(question, threadId, userCreatedAt, bulkFailureMessage((valid as PlanResult.Invalid).code))
            return true
        }
        val planResult = localLlmEngine.answerTaskPlan(question, candidateText, allowCreate).getOrElse {
            // Round-4l: only list-shaped requests fall back to the DB answer when
            // the model fails; mutation requests get an honest failure reply.
            val fallback = if (isListShapedBulkRequest(question)) {
                listReadFallbackReply(question, allTasks)
            } else null
            if (fallback != null) {
                postBulkReply(question, threadId, userCreatedAt, fallback)
                return true
            }
            postBulkReply(question, threadId, userCreatedAt, it.message ?: "The local model could not plan this.")
            return true
        }
        when (val parsed = BulkTaskPlanParser.parse(planResult)) {
            is PlanResult.Invalid -> {
                val fallback = if (isListShapedBulkRequest(question)) {
                    listReadFallbackReply(question, allTasks)
                } else null
                if (fallback != null) {
                    postBulkReply(question, threadId, userCreatedAt, fallback)
                } else {
                    // Round-5b defect 3: localize the failure reason by code so
                    // es users never see a raw English parse error. The English
                    // [message] is only a log/debug fallback.
                    postBulkReply(question, threadId, userCreatedAt, bulkFailureMessage(parsed.code))
                }
                return true
            }
            is PlanResult.Valid -> {
                val nowMillis = System.currentTimeMillis()
                val zone = TimeZone.getDefault().id
                val previewed = BulkTaskExecutor.preview(parsed.plan, allTasks, candidates, nowMillis, zone, question)
                if (previewed.isFailure) {
                    postBulkReply(question, threadId, userCreatedAt,
                        previewed.exceptionOrNull()?.message ?: "Could not resolve the tasks. Nothing was changed.")
                    return true
                }
                val plan = previewed.getOrThrow()
                // Round-4c defect: a valid "no match" plan (empty ops + a reply,
                // per the prompt's own contract) must post the model's honest
                // reply instead of crashing into a blind empty preview card.
                if (plan.ops.isEmpty()) {
                    postBulkReply(question, threadId, userCreatedAt,
                        plan.reply.ifBlank { "No matching tasks." })
                    return true
                }
                // List-only plans: answer immediately from the DB, no card needed.
                if (plan.ops.isNotEmpty() && plan.ops.all { it.verb == "list" }) {
                    val ids = plan.ops.flatMap { it.targetIds }.toSet()
                    val targets = allTasks.filter { it.id in ids }.sortedBy { it.id }
                    postBulkReply(question, threadId, userCreatedAt,
                        BulkTaskExecutor.listAnswer(targets).ifBlank { "No matching tasks." })
                    return true
                }
                proposeBulkPreview(question, threadId, userCreatedAt, plan)
                return true
            }
        }
    }

    /**
     * Round-4l: resolve a list-shaped instruction against the DB without the
     * model. Returns null when no list selector is derivable from the text so
     * the caller can post an honest failure instead of a wrong answer.
     */
    internal fun listReadFallbackReply(
        question: String,
        allTasks: List<com.charles.pocketassistant.data.db.entity.TaskEntity>
    ): String? {
        val selector = deriveListSelector(question) ?: return null
        val matched = TaskSelectorEvaluator.resolve(
            selector, allTasks, System.currentTimeMillis(), TimeZone.getDefault().id
        )
        return BulkTaskExecutor.listAnswer(matched).ifBlank { "No matching tasks." }
    }

    /**
     * Round-5b defect 3: map a bulk-plan failure [code] to a localized string.
     * The parser keeps honest English [PlanResult.Invalid.message] for logs and
     * tests; the UI never shows it raw.
     */
    internal fun bulkFailureMessage(code: com.charles.pocketassistant.ai.tasks.PlanReason): String =
        when (code) {
            com.charles.pocketassistant.ai.tasks.PlanReason.NO_JSON ->
                appContext.getString(R.string.bulk_plan_error_no_json)
            com.charles.pocketassistant.ai.tasks.PlanReason.BAD_JSON ->
                appContext.getString(R.string.bulk_plan_error_bad_json)
            com.charles.pocketassistant.ai.tasks.PlanReason.NO_OPS ->
                appContext.getString(R.string.bulk_plan_error_no_ops)
            com.charles.pocketassistant.ai.tasks.PlanReason.INVALID_PLAN ->
                appContext.getString(R.string.bulk_plan_error_invalid)
        }

    /**
     * Round-4l: true when a bulk instruction is a pure list/show read (list
     * verb + task group + no mutation verb). Used to gate the DB fallback for
     * list requests whose model plan is unparseable, without letting mutation
     * requests fall back to a list answer.
     */
    /**
     * Q&A guard (round-4m defect 2): a mutation-shaped request that falls
     * through to the Q&A path must never be allowed to claim the change
     * happened. Logic lives in the companion so unit tests can assert it.
     */
    private fun qaMutationGuardSuffix(userText: String): String? = Companion.qaMutationGuardSuffix(userText)

    internal fun isListShapedBulkRequest(question: String): Boolean {
        val lower = question.lowercase()
        // Round 5 (bilingual): list verbs EN + ES.
        val hasListVerb = Regex("\\b(list|show|display|enumerate|what are|what's|lista|mostrar|muestra|enumera)\\b").containsMatchIn(lower)
        if (!hasListVerb) return false
        val hasGroup = Companion.BULK_GROUP_PATTERN.containsMatchIn(lower)
        // Round 5: ES singular list shapes ("borra la primera tarea vencida")
        // carry no quantifier and no plural noun; the list verb + singular
        // task noun is enough to treat it as list-shaped.
        val esSingularListShape = Regex("\\b(tarea|recordatorio|evento)\\b").containsMatchIn(lower)
        if (!hasGroup) return false
        val mutationVerbs = Regex(
            "\\b(complete[sd]?|reopen[s]?|uncomplet(?:e|es|ed)|unmark|mark(?:s|ed)?|finish(?:es|ed)?|delet(?:e|es|ed)|remov(?:e|es|ed?)" +
                "|mov(?:e|es|ed|er)|shift(?:ed)?|reschedul(?:e|es|ed)|postpon(?:e|es|ed)" +
                "|edit[s]?|chang(?:e|es|ed)|updat(?:e|es|ed)|add(?:s|ed)?|creat(?:e|es|ed)" +
                "|cancel[l]?|archiv(?:e|es|ed)|snooz(?:e|es|ed)|tick" +
                "|completa[r]?|marc[aá]?[ar]?|borr[aá]?[ar]?|elimin[aá]?[ar]?" +
                "|reabr(?:e|ir|[ie][rt][oa]?s?)?|desmarc[aá]?[ar]?" +
                "|mov[aá]?[er]?|reprograma[r]?|edita[r]?|cambi[aá]?[ar]?|actualiza[r]?" +
                "|crea[r]?|agreg[aá]?[ar]?|a[ñn]ad(?:e|ir)|termina[r]?|cancela[r]?|archiva[r]?" +
                "|aplaza[r]?|tacha[r]?|posterga[r]?|quitar|quita|poner|pon|corre[r]?)\\b"
        )
        if (!mutationVerbs.containsMatchIn(lower)) return true
        // ES singular list shape wins over the mutation-verb exclusion:
        // "borra la primera tarea vencida" is a grounded bulk command whose
        // preview the user confirms before anything changes.
        return hasGroup || esSingularListShape
    }

    /**
     * Round-4l: DB-side list answer for pure list requests. Same capped rendering
     * as the executor's listAnswer, applied to rows resolved app-side.
     */
    private fun answerListReadFromDb(
        question: String,
        allTasks: List<com.charles.pocketassistant.data.db.entity.TaskEntity>
    ): String {
        val selector = deriveListSelector(question)
            ?: return "I can list your tasks, but I could not tell which ones you mean. Try “list all overdue tasks” or “show tasks due today”."
        val matched = TaskSelectorEvaluator.resolve(
            selector, allTasks, System.currentTimeMillis(), TimeZone.getDefault().id
        )
        // Round 6 Part 0: Use localized list answer
        val strings = com.charles.pocketassistant.ai.tasks.ContextBulkStrings(appContext)
        return BulkTaskExecutor.localizedListAnswer(strings, matched).ifBlank { "No matching tasks." }
    }

    private suspend fun postBulkReply(
        question: String,
        threadId: String,
        userCreatedAt: Long,
        reply: String
    ) {
        val now = System.currentTimeMillis()
        // Round 4c: persist only and let the Room observer emit the row.
        // Round-4b's defect 3 fix hand-appended a UI message with the
        // persisted id while the observer emitted the same row, crashing the
        // chat's LazyColumn with a duplicate-key error.
        chatRepository.saveMessage(
            threadId = threadId,
            role = "assistant",
            text = reply,
            createdAt = now
        )
        _state.value = _state.value.copy(
            running = false,
            runningLabel = ""
        )
    }

    private suspend fun proposeBulkPreview(
        question: String,
        threadId: String,
        userCreatedAt: Long,
        plan: BulkTaskExecutor.ResolvedPlan
    ) {
        val now = System.currentTimeMillis()
        // Round 6 Part 0: Use localized summary if available
        val strings = com.charles.pocketassistant.ai.tasks.ContextBulkStrings(appContext)
        // Round 6c: Always use localized summary, not the persisted English one.
        // ResolvedOp.summary is English (persisted for snapshot compatibility),
        // but the card must display in the active locale.
        val summary = plan.ops.joinToString("; ") { op ->
            val payload = com.charles.pocketassistant.ai.tasks.BulkOp(title = op.title)
            BulkTaskExecutor.localizedSummaryFor(strings, op.verb, op.targetIds.size, payload)
        }
        val planJson = assistantJson.encodeToString(
            BulkTaskExecutor.ResolvedPlan.serializer(),
            plan
        )
        val action = AssistantActionUi(
            // Round-4m defect 1: give the action its stable id up front so the
            // persisted row and the in-memory copy share the same id.
            id = "bulk-$now",
            type = "bulk_preview",
            title = summary.ifBlank { "Bulk task update" },
            // Round-4s: remove model reply from card details. The card should show
            // the executor's summary, not the model's conversational reply.
            details = summary.ifBlank { "Bulk task update" },
            scheduledForIso = "",
            scheduledForMillis = null,
            scheduledForLabel = "",
            confirmationLabel = appContext.getString(R.string.bulk_apply_prefix) +
                " ${plan.totalAffected} " +
                appContext.getString(R.string.bulk_apply_suffix),
            fallbackNote = planJson,
            status = AssistantActionStatus.PROPOSED
        )
        // Round 6c: Localize per-task change lines using BulkStrings.
        // ResolvedOp.changes is English (persisted for snapshot compatibility),
        // but the card must display in the active locale.
        val allTasks = taskRepository.getAll()
        val localizedOps = plan.ops.map { op ->
            val targets = allTasks.filter { it.id in op.targetIds }
            val localizedChanges = BulkTaskExecutor.localizedBuildChanges(
                strings, op.verb,
                com.charles.pocketassistant.ai.tasks.BulkOp(
                    title = op.title,
                    dueAt = op.dueAt,
                    shiftDays = op.shiftDays,
                    shiftWeeks = op.shiftWeeks,
                    notes = op.notes,
                    notesMode = op.notesMode,
                    recurrence = op.recurrence
                ),
                targets,
                now
            )
            op.copy(changes = localizedChanges)
        }
        val cardText = bulkPreviewCardText(plan.reply, summary, localizedOps, strings)
        // Round 4c: persist only and let the Room observer emit the row (the
        // round-4b hand-append crashed the chat with duplicate keys). The card
        // body now lists the per-task change lines the executor resolved so the
        // preview is not blind (old card showed only the model's reply).
        chatRepository.saveMessage(
            threadId = threadId,
            role = "assistant",
            text = cardText,
            createdAt = now,
            actionsJson = serializeActions(listOf(action))
        )
        _state.value = _state.value.copy(
            running = false,
            runningLabel = ""
        )
    }

    /**
     * Card body for a bulk preview. Logic lives in the companion (pure, testable).
     */
    internal fun bulkPreviewCardText(
        reply: String,
        summary: String,
        resolvedOps: List<BulkTaskExecutor.ResolvedOp>
    ): String = Companion.bulkPreviewCardText(reply, summary, resolvedOps)

    /**
     * Round 6c: Localized card body using BulkStrings from the active context.
     */
    internal fun bulkPreviewCardText(
        reply: String,
        summary: String,
        resolvedOps: List<BulkTaskExecutor.ResolvedOp>,
        strings: com.charles.pocketassistant.ai.tasks.BulkStrings
    ): String = Companion.bulkPreviewCardText(reply, summary, resolvedOps, strings)

    /**
     * Round 7 Part 0: Render stored undo feedback from its structured
     * "key|count" description (e.g. "bulk_undo_desc|3"). Legacy snapshots with a
     * plain English description degrade gracefully: shown as-is. The parse step is
     * shared with the tests via [BulkTaskApplier.parseUndoDescription].
     */
    internal fun renderUndoFeedback(appContext: android.content.Context, description: String): String {
        val parsed = BulkTaskApplier.parseUndoDescription(description)
        if (parsed == null) {
            // Legacy snapshot: plain English description, shown as-is (backward compat).
            return description
        }
        val (key, count) = parsed
        return when (key) {
            BulkTaskApplier.UNDO_DESC_KEY_BULK -> appContext.getString(R.string.bulk_undone_bulk, count)
            else -> description
        }
    }

    private fun isLocalModelFailure(reply: String): Boolean =
        reply.startsWith("Local model failed") ||
            reply.startsWith("Local model is not installed") ||
            reply == "The local model did not return a response."

    private fun isLowQualityResponse(result: AssistantChatResult): Boolean {
        val reply = result.reply.trim()
        if (isLocalModelFailure(reply)) return true
        // Too short to be useful (likely garbled)
        if (reply.length < 15) return true
        // Looks like raw JSON leaked through instead of a real reply
        if (reply.startsWith("{") || reply.startsWith("```")) return true
        // Generic fallback text from parser
        if (reply.contains("broken format") || reply.contains("could not parse")) return true
        return false
    }

    private fun isGenericApology(reply: String): Boolean {
        val lower = reply.lowercase().trim()
        return lower.contains("i cannot answer") ||
            lower.contains("i can't answer") ||
            lower.contains("i don't have enough") ||
            lower.contains("i do not have enough") ||
            lower.contains("sorry, i cannot") ||
            lower.contains("sorry, i can't") ||
            lower.contains("i'm not able to") ||
            lower.contains("i am not able to") ||
            (lower.contains("sorry") && lower.length < 80)
    }

    private suspend fun tryLocalWithOllamaFallback(
        question: String,
        localContext: String,
        fullContext: String,
        allowActions: Boolean,
        ollamaAvailable: Boolean
    ): AssistantChatResult {
        // LocalLlmEngine now retries internally with a simpler prompt variant
        val localResult = localLlmEngine.answerQuestionStructured(question, localContext, allowActions)
        if (isLocalModelFailure(localResult.reply) && ollamaAvailable) {
            _state.value = _state.value.copy(runningLabel = "Local model unavailable, falling back to Ollama...")
            return ollamaRepositoryImpl.answerQuestionStructured(question, fullContext, allowActions)
                .getOrElse { AssistantChatResult(reply = "Local model unavailable and Ollama fallback also failed: ${it.message.orEmpty()}") }
        }
        // If still low quality after engine's internal retry, try Ollama as last resort
        if (isLowQualityResponse(localResult) && ollamaAvailable) {
            Log.d("AssistantVM", "Low quality after local retries, trying Ollama...")
            _state.value = _state.value.copy(runningLabel = "Trying Ollama for a better answer...")
            return ollamaRepositoryImpl.answerQuestionStructured(question, fullContext, allowActions)
                .getOrElse { localResult }
        }
        return localResult
    }

    /**
     * Round-4m defect 2: post-check for Q&A replies to mutation-shaped
     * requests. The Q&A path has no ability to change tasks, so any reply that
     * claims a change happened is a hallucination. When the guard fires, the
     * reply is replaced with an honest "nothing was changed" message.
     */
    private fun qaMutationGuardResult(userText: String, result: AssistantChatResult): AssistantChatResult {
        val guarded = Companion.qaMutationGuardResult(userText, result.reply)
        if (guarded == result.reply) return result
        Log.w("AssistantVM", "Q&A hallucinated success on mutation-shaped request; replacing with honest reply")
        return result.copy(reply = guarded, actions = emptyList())
    }

    private suspend fun tryOllamaWithLocalFallback(
        question: String,
        ollamaContext: String,
        localContext: String,
        allowActions: Boolean
    ): AssistantChatResult {
        val ollamaResult = ollamaRepositoryImpl.answerQuestionStructured(question, ollamaContext, allowActions)
        return ollamaResult.getOrElse {
            _state.value = _state.value.copy(runningLabel = "Using local model (Ollama didn’t respond)…")
            localLlmEngine.answerQuestionStructured(question, localContext, allowActions)
        }
    }

    fun confirmAssistantAction(messageId: String, actionId: String) {
        val action = _state.value.messages
            .firstOrNull { it.id == messageId }
            ?.actions
            ?.firstOrNull { it.id == actionId }
            ?: return
        if (action.status != AssistantActionStatus.PROPOSED) return
        updateAction(messageId, actionId) { it.copy(status = AssistantActionStatus.APPLYING, feedback = "") }
        viewModelScope.launch {
            // Round-4 Part 2: bulk_preview — apply the resolved plan, re-sync
            // alarms per affected id, persist the undo snapshot in feedback.
            if (action.type == "bulk_preview") {
                val bulkUpdated = runCatching {
                    val plan = assistantJson.decodeFromString(
                        BulkTaskExecutor.ResolvedPlan.serializer(),
                        action.fallbackNote
                    )
                    val db = com.charles.pocketassistant.di.AppModule.instance(appContext)
                    val applier = BulkTaskApplier(taskRepository, db.taskDao(), itemRepository)
                    val allTasks = taskRepository.getAll()
                    val snapshot = applier.apply(plan, allTasks).getOrElse { error ->
                        error("Bulk apply failed: ${error.message ?: "unknown error"}")
                    }
                    // One scheduling owner: re-sync alarms for every affected id.
                    val affectedIds = (plan.ops.flatMap { it.targetIds } + snapshot.createdIds).distinct()
                    for (id in affectedIds) {
                        AlarmScheduler.sync(appContext, id)
                    }
                    val snapshotJson = BulkTaskApplier.snapshotToJson(snapshot)
                    // Round 6 Part 0: Localized feedback
                    val feedbackText = appContext.getString(R.string.bulk_applied_count, plan.totalAffected) +
                        " " + appContext.getString(R.string.bulk_undo_hint)
                    action.copy(
                        status = AssistantActionStatus.CONFIRMED,
                        feedback = feedbackText,
                        fallbackNote = snapshotJson
                    )
                }.getOrElse { error ->
                    action.copy(
                        status = AssistantActionStatus.FAILED,
                        // Round 6c: Localized feedback
                        feedback = error.message ?: com.charles.pocketassistant.ai.tasks.ContextBulkStrings(appContext).feedbackCouldNotApplyBulk()
                    )
                }
                updateAction(messageId, actionId) { bulkUpdated }
                persistMessageState(messageId)
                return@launch
            }
            val updated = runCatching {
                val itemId = UUID.randomUUID().toString()
                val now = System.currentTimeMillis()
                // Create a visible item on the home screen
                itemRepository.insert(
                    ItemEntity(
                        id = itemId,
                        type = "assistant",
                        sourceApp = null,
                        localUri = null,
                        thumbnailUri = null,
                        rawText = buildItemRawText(action),
                        createdAt = now,
                        classification = classificationForAction(action)
                    )
                )
                aiRepository.saveEditedResult(
                    itemId = itemId,
                    rawOutput = "{}",
                    fallbackSummary = buildItemSummary(action),
                    modelName = "assistant"
                )
                when (action.type) {
                    "create_task" -> {
                        val created = TaskEntity(
                            id = UUID.randomUUID().toString(),
                            itemId = itemId,
                            title = action.title,
                            details = action.details.ifBlank { null },
                            dueAt = action.scheduledForMillis,
                            isDone = false,
                            createdAt = now
                        )
                        taskRepository.addTask(created)
                        // Round 3: alarms for the new task (no-op unless enabled)
                        com.charles.pocketassistant.alarm.AlarmScheduler.schedule(appContext, created)
                        action.copy(
                            status = AssistantActionStatus.CONFIRMED,
                            feedback = appContext.getString(R.string.feedback_task_added)
                        )
                    }
                    "create_reminder" -> {
                        val remindAt = action.scheduledForMillis
                            ?: error("I still need a full date and time before I can add that reminder.")
                        val reminderId = UUID.randomUUID().toString()
                        taskRepository.addReminder(
                            ReminderEntity(
                                id = reminderId,
                                itemId = itemId,
                                title = action.title,
                                remindAt = remindAt,
                                createdAt = now
                            )
                        )
                        reminderScheduler.schedule(reminderId, action.title, remindAt)
                        action.copy(
                            status = AssistantActionStatus.CONFIRMED,
                            feedback = appContext.getString(R.string.feedback_reminder_added_for, AssistantDateTimeParser.formatForDisplay(remindAt))
                        )
                    }
                    else -> error("Unsupported assistant action.")
                }
            }.getOrElse { error ->
                action.copy(
                    status = AssistantActionStatus.FAILED,
                    // Round 6c: Localized feedback
                    feedback = error.message ?: com.charles.pocketassistant.ai.tasks.ContextBulkStrings(appContext).feedbackCouldNotApplyAction()
                )
            }
            updateAction(messageId, actionId) { updated }
            persistMessageState(messageId)
        }
    }

    fun dismissAssistantAction(messageId: String, actionId: String) {
        updateAction(messageId, actionId) {
            if (it.status == AssistantActionStatus.PROPOSED || it.status == AssistantActionStatus.FAILED) {
                // Round 6c: Localized feedback
                it.copy(status = AssistantActionStatus.DISMISSED, feedback = com.charles.pocketassistant.ai.tasks.ContextBulkStrings(appContext).feedbackDismissed())
            } else {
                it
            }
        }
        viewModelScope.launch { persistMessageState(messageId) }
    }

    /**
     * Round-4 Part 2: undo a CONFIRMED bulk_preview action. Restores the
     * persisted [BulkTaskApplier.UndoSnapshot] field-for-field (survives app
     * restarts because the snapshot rides in the persisted action payload),
     * then re-syncs alarms for every affected id.
     */
    fun undoBulkAction(messageId: String, actionId: String) {
        val action = _state.value.messages
            .firstOrNull { it.id == messageId }
            ?.actions
            ?.firstOrNull { it.id == actionId }
            ?: return
        if (action.type != "bulk_preview" || action.status != AssistantActionStatus.CONFIRMED) return
        val snapshot = BulkTaskApplier.snapshotFromJson(action.fallbackNote)
        if (snapshot == null) {
            updateAction(messageId, actionId) {
                // Round 6c: Localized feedback
                it.copy(status = AssistantActionStatus.FAILED, feedback = com.charles.pocketassistant.ai.tasks.ContextBulkStrings(appContext).feedbackUndoMissing())
            }
            return
        }
        updateAction(messageId, actionId) { it.copy(status = AssistantActionStatus.APPLYING, feedback = "") }
        viewModelScope.launch {
            val undone = runCatching {
                val db = com.charles.pocketassistant.di.AppModule.instance(appContext)
                val applier = BulkTaskApplier(taskRepository, db.taskDao(), itemRepository)
                val affectedIds = applier.undo(snapshot)
                for (id in affectedIds) {
                    AlarmScheduler.sync(appContext, id)
                }
                action.copy(
                    status = AssistantActionStatus.DISMISSED,
                    // Round 7 Part 0: Structured undo feedback (key|count), rendered from resources.
                    // Legacy snapshots (plain English description) degrade gracefully.
                    feedback = renderUndoFeedback(appContext, snapshot.description),
                    fallbackNote = ""
                )
            }.getOrElse { error ->
                action.copy(
                    status = AssistantActionStatus.FAILED,
                    // Round 6c: Localized feedback
                    feedback = error.message ?: com.charles.pocketassistant.ai.tasks.ContextBulkStrings(appContext).feedbackCouldNotUndoBulk()
                )
            }
            updateAction(messageId, actionId) { undone }
            persistMessageState(messageId)
        }
    }

    // Context building is now handled by DirectAnswerEngine.buildStructuredContext()

    private fun updateAction(
        messageId: String,
        actionId: String,
        transform: (AssistantActionUi) -> AssistantActionUi
    ) {
        _state.value = _state.value.copy(
            messages = _state.value.messages.map { message ->
                if (message.id != messageId) {
                    message
                } else {
                    message.copy(
                        actions = message.actions.map { action ->
                            if (action.id == actionId) transform(action) else action
                        }
                    )
                }
            }
        )
    }

    private fun observeThreads() {
        viewModelScope.launch {
            chatRepository.observeThreads().collect { threads ->
                val threadUi = threads.map {
                    AssistantThreadUi(
                        id = it.id,
                        title = it.title,
                        updatedAt = it.updatedAt
                    )
                }
                val currentTitle = threadUi.firstOrNull { it.id == _state.value.currentThreadId }?.title
                    ?: _state.value.currentThreadTitle
                _state.value = _state.value.copy(
                    threads = threadUi,
                    currentThreadTitle = currentTitle
                )
                if (_state.value.currentThreadId.isBlank() && threadUi.isNotEmpty()) {
                    openThread(threadUi.first().id)
                }
            }
        }
    }

    private fun normalizeAssistantActionType(question: String, suggestedType: String, scheduledFor: String): String {
        val lowerQuestion = question.lowercase()
        val looksLikeReminderIntent = listOf("remind", "reminder", "appointment", "schedule", "calendar")
            .any(lowerQuestion::contains)
        return if (suggestedType == "create_task" && scheduledFor.isNotBlank() && looksLikeReminderIntent) {
            "create_reminder"
        } else {
            suggestedType
        }
    }

    private fun shouldAllowActionSuggestions(question: String): Boolean {
        val normalized = question.lowercase().trim()
        // Questions asking FOR information should never auto-create things
        val infoPatterns = listOf(
            "^what'?s?\\b", "^when'?s?\\b", "^where'?s?\\b", "^who'?s?\\b", "^how\\b",
            "^whens\\b", "^wheres\\b", "^whos\\b", "^whats\\b",
            "^tell me\\b", "^show me\\b", "^list\\b", "^do i\\b",
            "^is (?:there|my|the)\\b", "^are (?:there|my|the)\\b",
            "^any\\b", "^which\\b", "^can you (?:tell|show|check|look)\\b",
            "\\bwhen is\\b", "\\bwhen'?s\\b", "\\bhow much\\b"
        )
        if (infoPatterns.any { Regex(it).containsMatchIn(normalized) }) return false

        val directActionPatterns = listOf(
            "\\bremind me\\b",
            "\\bset a reminder\\b",
            "\\bcreate a reminder\\b",
            "\\bschedule\\b",
            "\\badd (a )?task\\b",
            "\\bcreate (a )?task\\b",
            "\\bmake (a )?task\\b",
            "\\badd this to my (tasks|todo|to-do|checklist|calendar)\\b",
            "\\bput this on my calendar\\b",
            "\\bcreate an appointment\\b",
            "\\bset an appointment\\b",
            // Informational statements that imply tracking
            "\\b(?:i have|i got|i've got|there'?s) (?:a |an )?(?:dentist|doctor|appointment|meeting|bill|payment|deadline)\\b",
            "\\b(?:bill|payment|rent|invoice) (?:is )?due\\b",
            "\\bdue (?:on|by|next|this|tomorrow)\\b",
            "\\bneed to (?:pay|remember|do|finish|complete|submit)\\b",
            "\\bdon'?t forget\\b",
            "\\btrack (?:this|my|a)\\b"
        )
        if (directActionPatterns.any { Regex(it).containsMatchIn(normalized) }) return true
        val imperativeStart = listOf("remind", "schedule", "add", "create", "set", "put", "track")
        return imperativeStart.any { normalized.startsWith("$it ") }
    }

    /**
     * When the local model says "I've added X" in the reply but returns no actions,
     * extract the action from the user's question so we can auto-execute it.
     */
    private fun extractFallbackAction(question: String, reply: String): AssistantActionUi? {
        val lower = question.lowercase()
        // Determine type from question intent
        val isReminder = listOf("remind", "appointment", "schedule", "calendar", "bill", "due", "payment")
            .any { lower.contains(it) }
        val type = if (isReminder) "create_reminder" else "create_task"

        // Extract a title: use the model's reply to find keywords, or derive from question
        val title = extractTitleFromQuestion(question)
        if (title.isBlank()) return null

        // Extract amount if mentioned
        val amountMatch = Regex("""\$?\d+(?:\.\d{2})?""").find(question)
        val amount = amountMatch?.value?.let { if (!it.startsWith("$")) "$$it" else it }

        // Extract date from question using relative day names
        val scheduledFor = extractDateFromQuestion(question)

        val details = buildString {
            if (amount != null) append(amount)
            if (scheduledFor.isBlank() && amount == null) {
                // No details to add
            }
        }.trim()

        val scheduledMillis = if (scheduledFor.isNotBlank()) {
            AssistantDateTimeParser.parseToEpochMillis(scheduledFor)
        } else null

        return AssistantActionUi(
            type = type,
            title = title,
            details = details,
            scheduledForIso = scheduledFor,
            scheduledForMillis = scheduledMillis,
            scheduledForLabel = AssistantDateTimeParser.formatForDisplay(scheduledMillis),
            confirmationLabel = if (type == "create_reminder") "Add reminder" else "Add task",
            fallbackNote = ""
        )
    }

    private fun extractTitleFromQuestion(question: String): String {
        val patterns = listOf(
            // "add a bill for electric" / "create a new task for groceries"
            Regex("""(?:add|create|make|set up)\s+(?:a\s+)?(?:new\s+)?(.+?)(?:\s+for\s+(?:me|us))?(?:\.\s*its|\.\s*it's|,\s*its|,\s*it's|\.\s*due|,\s*due|$)""", RegexOption.IGNORE_CASE),
            Regex("""(?:add|create|make)\s+(?:a\s+)?(?:new\s+)?(.+?)(?:\s*\.\s*|\s*,\s*|$)""", RegexOption.IGNORE_CASE),
            // "remind me to call dentist"
            Regex("""remind me (?:to |about )?(.+?)(?:\s+(?:on|at|by|tomorrow|next|this)\b|$)""", RegexOption.IGNORE_CASE),
            // "I have a dentist appointment in two weeks" / "I got a meeting tomorrow"
            Regex("""(?:i have|i got|i've got|there'?s)\s+(?:a\s+|an\s+)?(.+?)(?:\s+(?:in|on|at|next|this|tomorrow|due)\b|$)""", RegexOption.IGNORE_CASE),
            // "need to pay rent by Friday"
            Regex("""need to\s+(.+?)(?:\s+(?:by|before|on|at)\b|$)""", RegexOption.IGNORE_CASE),
            // "bill is due next Tuesday"
            Regex("""(.+?)\s+(?:is\s+)?due\s""", RegexOption.IGNORE_CASE)
        )
        for (pattern in patterns) {
            val match = pattern.find(question)?.groupValues?.getOrNull(1)?.trim()
            if (!match.isNullOrBlank() && match.length >= 3) {
                return match.replaceFirstChar { it.uppercase() }
            }
        }
        // Last resort: strip common verbs and use as title
        return question.replace(Regex("""^(add|create|make|set|remind me to|remind me about|i have |i got |i've got )\s*""", RegexOption.IGNORE_CASE), "")
            .trim()
            .take(60)
            .replaceFirstChar { it.uppercase() }
    }

    private fun extractDateFromQuestion(question: String): String {
        val lower = question.lowercase()
        val today = java.time.LocalDate.now()
        val dayNames = mapOf(
            "monday" to java.time.DayOfWeek.MONDAY,
            "tuesday" to java.time.DayOfWeek.TUESDAY,
            "wednesday" to java.time.DayOfWeek.WEDNESDAY,
            "thursday" to java.time.DayOfWeek.THURSDAY,
            "friday" to java.time.DayOfWeek.FRIDAY,
            "saturday" to java.time.DayOfWeek.SATURDAY,
            "sunday" to java.time.DayOfWeek.SUNDAY
        )
        // "in X days/weeks/months"
        val relativeMatch = Regex("""in (\d+|a|an|two|three|four|five|six) (day|week|month)s?""").find(lower)
        if (relativeMatch != null) {
            val numStr = relativeMatch.groupValues[1]
            val num = when (numStr) {
                "a", "an" -> 1L
                "two" -> 2L
                "three" -> 3L
                "four" -> 4L
                "five" -> 5L
                "six" -> 6L
                else -> numStr.toLongOrNull() ?: 1L
            }
            val target = when (relativeMatch.groupValues[2]) {
                "day" -> today.plusDays(num)
                "week" -> today.plusWeeks(num)
                "month" -> today.plusMonths(num)
                else -> today.plusDays(num)
            }
            return "${target}T09:00"
        }
        // "next week" (no specific day)
        if (lower.contains("next week")) {
            return "${today.plusWeeks(1)}T09:00"
        }
        // Check for "next <day>" or just "<day>"
        for ((name, dow) in dayNames) {
            if (lower.contains(name)) {
                val target = today.with(java.time.temporal.TemporalAdjusters.next(dow))
                return "${target}T09:00"
            }
        }
        if (lower.contains("tomorrow")) {
            return "${today.plusDays(1)}T09:00"
        }
        if (lower.contains("today")) {
            return "${today}T18:00"
        }
        // Try ISO date pattern in the question
        val isoMatch = Regex("""\d{4}-\d{2}-\d{2}""").find(question)
        if (isoMatch != null) {
            return "${isoMatch.value}T09:00"
        }
        return ""
    }

    /**
     * Auto-execute proposed actions: create tasks/reminders immediately
     * and also create a visible Item on the home screen.
     */
    private suspend fun autoExecuteActions(actions: List<AssistantActionUi>): List<AssistantActionUi> {
        return actions.map { action ->
            runCatching {
                val itemId = UUID.randomUUID().toString()
                val now = System.currentTimeMillis()
                val classification = classificationForAction(action)
                // Create a visible item on the home screen
                itemRepository.insert(
                    ItemEntity(
                        id = itemId,
                        type = "assistant",
                        sourceApp = null,
                        localUri = null,
                        thumbnailUri = null,
                        rawText = buildItemRawText(action),
                        createdAt = now,
                        classification = classification
                    )
                )
                // Create an AI result so the detail screen shows a summary
                aiRepository.saveEditedResult(
                    itemId = itemId,
                    rawOutput = "{}",
                    fallbackSummary = buildItemSummary(action),
                    modelName = "assistant"
                )
                when (action.type) {
                    "create_task" -> {
                        val created = TaskEntity(
                            id = UUID.randomUUID().toString(),
                            itemId = itemId,
                            title = action.title,
                            details = action.details.ifBlank { null },
                            dueAt = action.scheduledForMillis,
                            isDone = false,
                            createdAt = now
                        )
                        taskRepository.addTask(created)
                        com.charles.pocketassistant.alarm.AlarmScheduler.schedule(appContext, created)
                        action.copy(status = AssistantActionStatus.CONFIRMED, feedback = appContext.getString(R.string.feedback_task_added))
                    }
                    "create_reminder" -> {
                        val remindAt = action.scheduledForMillis
                        if (remindAt != null) {
                            val reminderId = UUID.randomUUID().toString()
                            taskRepository.addReminder(
                                ReminderEntity(
                                    id = reminderId,
                                    itemId = itemId,
                                    title = action.title,
                                    remindAt = remindAt,
                                    createdAt = now
                                )
                            )
                            reminderScheduler.schedule(reminderId, action.title, remindAt)
                            action.copy(status = AssistantActionStatus.CONFIRMED, feedback = appContext.getString(R.string.feedback_reminder_set))
                        } else {
                            // No date — create as task instead
                            val fallbackTask = TaskEntity(
                                id = UUID.randomUUID().toString(),
                                itemId = itemId,
                                title = action.title,
                                details = action.details.ifBlank { null },
                                dueAt = null,
                                isDone = false,
                                createdAt = now
                            )
                            taskRepository.addTask(fallbackTask)
                            com.charles.pocketassistant.alarm.AlarmScheduler.schedule(appContext, fallbackTask)
                            action.copy(status = AssistantActionStatus.CONFIRMED, feedback = appContext.getString(R.string.feedback_added_as_task))
                        }
                    }
                    else -> action.copy(status = AssistantActionStatus.FAILED, feedback = appContext.getString(R.string.feedback_unknown_action))
                }
            }.getOrElse { e ->
                action.copy(status = AssistantActionStatus.FAILED, feedback = e.message ?: "Failed.")
            }
        }
    }

    private fun classificationForAction(action: AssistantActionUi): String {
        val titleLower = action.title.lowercase()
        return when {
            listOf("bill", "payment", "invoice", "rent", "electric", "water", "gas", "internet", "phone")
                .any { titleLower.contains(it) } -> "bill"
            listOf("appointment", "dentist", "doctor", "meeting", "interview")
                .any { titleLower.contains(it) } -> "appointment"
            else -> "note"
        }
    }

    private fun buildItemRawText(action: AssistantActionUi): String = buildString {
        append(action.title)
        if (action.details.isNotBlank()) {
            append("\n")
            append(action.details)
        }
        if (action.scheduledForLabel.isNotBlank()) {
            append("\nDue: ")
            append(action.scheduledForLabel)
        }
    }

    private fun buildItemSummary(action: AssistantActionUi): String = buildString {
        append(action.title)
        if (action.scheduledForLabel.isNotBlank()) {
            append(" — ")
            append(action.scheduledForLabel)
        }
    }

    private fun buildAutoExecuteReply(actions: List<AssistantActionUi>): String {
        val confirmed = actions.filter { it.status == AssistantActionStatus.CONFIRMED }
        val failed = actions.filter { it.status == AssistantActionStatus.FAILED }
        return buildString {
            for (action in confirmed) {
                val label = if (action.type == "create_reminder") "Reminder" else "Task"
                append("Done! $label \"${action.title}\" added")
                if (action.scheduledForLabel.isNotBlank()) {
                    append(" for ${action.scheduledForLabel}")
                }
                appendLine(".")
            }
            for (action in failed) {
                appendLine("Could not add \"${action.title}\": ${action.feedback}")
            }
        }.trim()
    }

    private fun defaultReferenceLabel(item: ItemEntity): String {
        val kind = item.classification?.replaceFirstChar { it.uppercase() } ?: "Item"
        return "Open $kind"
    }

    private suspend fun currentThreadId(): String {
        val existing = _state.value.currentThreadId
        if (existing.isNotBlank()) return existing
        val thread = chatRepository.getLatestOrCreate()
        openThread(thread.id)
        return thread.id
    }

    private fun introMessage() = AssistantMessage(
        id = "assistant-intro",
        role = "assistant",
        text = appContext.getString(R.string.assistant_intro_hint),
        createdAt = 0L
    )

    private fun stripIntroMessages(messages: List<AssistantMessage>): List<AssistantMessage> =
        messages.filterNot { it.id == "assistant-intro" }

    private fun mapPersistedMessage(message: ChatMessageEntity): AssistantMessage {
        // Round-4m defect 1: decoding + id restore moved to the companion so the
        // round-trip is unit-testable (see deserializeActions).
        val actions = deserializeActions(message.actionsJson)
        val references = runCatching {
            assistantJson.decodeFromString(
                ListSerializer(AssistantItemReference.serializer()),
                message.referencesJson.ifBlank { "[]" }
            )
        }.getOrDefault(emptyList()).map {
            AssistantReferenceUi(itemId = it.itemId, label = it.label)
        }
        return AssistantMessage(
            id = message.id,
            role = message.role,
            text = message.text,
            createdAt = message.createdAt,
            actions = actions,
            references = references
        )
    }

    // Round-4m defect 1: serializeActions moved to the companion object so the
    // id round-trip is unit-testable; call sites resolve to the companion.

    private fun serializeReferences(references: List<AssistantReferenceUi>): String =
        assistantJson.encodeToString(
            ListSerializer(AssistantItemReference.serializer()),
            references.map { AssistantItemReference(itemId = it.itemId, label = it.label) }
        )

    private suspend fun persistMessageState(messageId: String) {
        val message = _state.value.messages.firstOrNull { it.id == messageId } ?: return
        chatRepository.updateMessagePayload(
            messageId = messageId,
            actionsJson = serializeActions(message.actions),
            referencesJson = serializeReferences(message.references)
        )
    }

    @Suppress("UNUSED_PARAMETER")
    private fun resolveAssistantReferences(
        responseReferences: List<AssistantItemReference>,
        question: String,
        reply: String,
        recentItems: List<ItemEntity>,
        relevantItems: List<com.charles.pocketassistant.ai.RelevantItem> = emptyList()
    ): List<AssistantReferenceUi> {
        // 1. Explicit references from the LLM response (by item ID)
        val explicit = responseReferences.mapNotNull { reference ->
            val matched = recentItems.firstOrNull { it.id == reference.itemId } ?: return@mapNotNull null
            AssistantReferenceUi(
                itemId = matched.id,
                label = reference.label.ifBlank { defaultReferenceLabel(matched) }
            )
        }
        if (explicit.isNotEmpty()) return explicit

        // 2. Use semantically matched items from RAG retrieval (much more accurate)
        val topRelevant = relevantItems.firstOrNull { it.relevanceScore > 0.15f }
        if (topRelevant != null) {
            return listOf(AssistantReferenceUi(topRelevant.item.id, defaultReferenceLabel(topRelevant.item)))
        }

        return emptyList()
    }


}

@HiltViewModel
class ItemDetailViewModel @Inject constructor(
    private val itemRepository: ItemRepository,
    private val aiRepository: AiRepository,
    private val taskRepository: TaskRepository,
    private val reminderScheduler: ReminderScheduler,
    private val calendarSyncHelper: com.charles.pocketassistant.util.CalendarSyncHelper,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {
    fun observeItem(itemId: String) = itemRepository.observeById(itemId)
    fun observeLatestResult(itemId: String) = aiRepository.observeLatest(itemId)

    private val _rerunning = MutableStateFlow(false)
    val rerunning: StateFlow<Boolean> = _rerunning

    private val _calendarStatus = MutableStateFlow("")
    val calendarStatus: StateFlow<String> = _calendarStatus

    fun hasCalendarPermission(): Boolean = calendarSyncHelper.hasCalendarPermission()

    fun addAppointmentToCalendar(result: com.charles.pocketassistant.domain.model.AiExtractionResult) {
        val info = result.appointmentInfo
        val dateStr = info.date.ifBlank { result.entities.dates.firstOrNull() ?: "" }
        val startMillis = AssistantDateTimeParser.parseToEpochMillis(dateStr)
        if (startMillis == null) {
            _calendarStatus.value = "Could not parse date: $dateStr"
            return
        }
        val eventId = calendarSyncHelper.insertEvent(
            title = info.title.ifBlank { result.summary },
            description = result.summary,
            startMillis = startMillis,
            location = info.location
        )
        _calendarStatus.value = if (eventId != null) "Added to calendar" else "Failed — check calendar permissions"
    }

    fun addBillToCalendar(result: com.charles.pocketassistant.domain.model.AiExtractionResult) {
        val info = result.billInfo
        val dateStr = info.dueDate.ifBlank { result.entities.dates.firstOrNull() ?: "" }
        val millis = AssistantDateTimeParser.parseToEpochMillis(dateStr)
        if (millis == null) {
            _calendarStatus.value = "Could not parse due date: $dateStr"
            return
        }
        val eventId = calendarSyncHelper.insertBillReminder(
            vendor = info.vendor.ifBlank { "Bill" },
            amount = info.amount,
            dueDateMillis = millis
        )
        _calendarStatus.value = if (eventId != null) "Bill reminder added to calendar" else "Failed — check calendar permissions"
    }

    fun clearCalendarStatus() { _calendarStatus.value = "" }

    private val _deleted = MutableStateFlow(false)
    val deleted: StateFlow<Boolean> = _deleted

    fun deleteItem(itemId: String) = viewModelScope.launch {
        // Round-3: cancel every pending alarm for the item's tasks BEFORE the
        // cascade delete wipes the rows (the DAO delete is fire-and-forget and
        // we cannot enumerate task ids afterwards).
        val db = com.charles.pocketassistant.di.AppModule.instance(appContext)
        for (task in db.taskDao().getAll()) {
            if (task.itemId == itemId) {
                com.charles.pocketassistant.alarm.AlarmScheduler.cancel(appContext, task.id)
            }
        }
        itemRepository.delete(itemId)
        _deleted.value = true
    }

    fun rerunLocal(itemId: String, rawText: String, sourceType: String) = viewModelScope.launch {
        Log.d("ItemDetailVM", "rerunLocal: itemId=$itemId textLen=${rawText.length} type=$sourceType")
        if (rawText.isBlank()) {
            Log.w("ItemDetailVM", "rerunLocal: rawText is blank, skipping")
            return@launch
        }
        _rerunning.value = true
        try {
            val result = aiRepository.runWithMode(itemId, rawText, AiMode.LOCAL, sourceType)
            Log.d("ItemDetailVM", "rerunLocal done: summary=${result.summary.take(80)} class=${result.classification}")
            itemRepository.updateClassification(itemId, result.classification)
        } catch (e: Exception) {
            Log.e("ItemDetailVM", "rerunLocal failed", e)
        } finally {
            _rerunning.value = false
        }
    }

    fun sendToOllama(itemId: String, rawText: String, sourceType: String) = viewModelScope.launch {
        Log.d("ItemDetailVM", "sendToOllama: itemId=$itemId textLen=${rawText.length} type=$sourceType")
        _rerunning.value = true
        try {
            val result = aiRepository.runWithMode(itemId, rawText, AiMode.OLLAMA, sourceType)
            Log.d("ItemDetailVM", "sendToOllama done: summary=${result.summary.take(80)} class=${result.classification}")
            itemRepository.updateClassification(itemId, result.classification)
        } catch (e: Exception) {
            Log.e("ItemDetailVM", "sendToOllama failed", e)
        } finally {
            _rerunning.value = false
        }
    }

    fun saveEditedResult(itemId: String, summary: String, extractedJson: String, modelName: String) = viewModelScope.launch {
        val result = aiRepository.saveEditedResult(itemId, extractedJson, summary, modelName)
        itemRepository.updateClassification(itemId, result.classification)
    }

    fun addTaskFromExtraction(itemId: String, title: String, details: String?) = viewModelScope.launch {
        val task = TaskEntity(
            id = UUID.randomUUID().toString(),
            itemId = itemId,
            title = title,
            details = details,
            dueAt = null,
            isDone = false,
            createdAt = System.currentTimeMillis()
        )
        taskRepository.addTask(task)
        com.charles.pocketassistant.alarm.AlarmScheduler.schedule(appContext, task)
    }

    fun createReminder(itemId: String, title: String, remindAt: Long) = viewModelScope.launch {
        val id = UUID.randomUUID().toString()
        taskRepository.addReminder(
            ReminderEntity(
                id = id,
                itemId = itemId,
                title = title,
                remindAt = remindAt,
                createdAt = System.currentTimeMillis()
            )
        )
        reminderScheduler.schedule(id, title, remindAt)
    }
}

@HiltViewModel
class TasksViewModel @Inject constructor(
    private val taskRepository: TaskRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {
    private fun startOfDay(now: Long): Long {
        val zone = java.util.TimeZone.getDefault()
        val cal = java.util.Calendar.getInstance(zone).apply { timeInMillis = now }
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private val dayStart = startOfDay(System.currentTimeMillis())
    private val nextDay = dayStart + 24L * 60L * 60L * 1000L

    // Round-21 DEFECT 4: calendar taps arrive through the "tasks/{taskId}"
    // route; the focused row is resolved from the reactive streams below
    // (the task may live in any tab, so it is matched by id).
    private val _focusedTaskId = MutableStateFlow<String?>(null)

    /** Id of the task opened from a calendar occurrence tap (null = none). */
    val focusedTaskId: StateFlow<String?> = _focusedTaskId.asStateFlow()

    /** Called by TasksScreen after the focused row has been scrolled into view. */
    fun consumeFocusedTask() {
        _focusedTaskId.value = null
    }

    /** Set by TasksScreen when a "tasks/{taskId}" route arrives (calendar tap). */
    fun setFocusedTask(taskId: String) {
        _focusedTaskId.value = taskId
    }

    /** Resolve the focused task's current row from the observed tab lists. */
    fun focusedTask(): TaskEntity? {
        val id = _focusedTaskId.value ?: return null
        return (done.value + today.value + upcoming.value + open.value)
            .firstOrNull { it.id == id }
    }
    // Round-3c defect F: Today includes overdue open tasks, so only the end
    // boundary matters; the old (dayStart, nextDay) window hid yesterday's
    // tasks from every tab.
    val today = taskRepository.observeToday(nextDay)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val upcoming = taskRepository.observeUpcoming(nextDay)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val open = taskRepository.observeOpen().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val done = taskRepository.observeDone().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    // Round 17: distinct list names for the list picker and list filter.
    val listNames = taskRepository.observeListNames().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun toggle(task: TaskEntity) = viewModelScope.launch {
        taskRepository.setDone(task.id, !task.isDone)
        // Round-3b defect 1: re-read the fresh row and rebuild its alarm via
        // sync(). For recurring tasks completion stays open with an advanced
        // dueAt, so sync arms the NEXT occurrence (old: the stale dueAt alarm
        // was left to fire again). For done/missing rows sync cancels any
        // stale alarm. Re-opening picks the task up again through sync too.
        com.charles.pocketassistant.alarm.AlarmScheduler.sync(appContext, task.id)
    }

    /**
     * Add a one-time task. Round-2d defect 1: [dueAtLocal]/[timeZone] persist
     * the picked date for NONE-recurrence tasks; dueAt is computed in the
     * task's own zone with the same engine the recurring path uses, so the
     * stored wall time and the stored instant always agree.
     */
    fun addManualTask(
        title: String,
        dueAtLocal: String? = null,
        timeZone: String? = null,
        listName: String? = null
    ) = viewModelScope.launch {
        if (title.isBlank()) return@launch
        val zone = timeZone ?: java.time.ZoneId.systemDefault().id
        val dueAt = dueAtLocal?.let { RecurrenceEngine.localStringToMillis(it, zone) }
        val task = TaskEntity(
            id = UUID.randomUUID().toString(),
            itemId = null,
            title = title.trim(),
            details = null,
            dueAt = dueAt,
            isDone = false,
            createdAt = System.currentTimeMillis(),
            timeZone = zone,
            dueAtLocal = dueAtLocal,
            listName = listName
        )
        taskRepository.addTask(task)
        com.charles.pocketassistant.alarm.AlarmScheduler.schedule(appContext, task)
    }

    /**
     * Add a recurring task with a due date and recurrence pattern.
     * [dueAtLocal] is ISO local date-time with seconds, e.g. "2027-03-15T09:00:00".
     * [timeZone] is an IANA id, e.g. "America/New_York".
     * [recurrenceAnchor] is the immutable wall-time anchor; if null, defaults to [dueAtLocal].
     * [feb29Policy] is the policy for Feb-29 anchors; defaults to FEB_28.
     */
    fun addRecurringTask(
        title: String,
        dueAtLocal: String,
        timeZone: String,
        recurrence: Recurrence,
        recurrenceAnchor: String? = null,
        feb29Policy: Feb29Policy = Feb29Policy.FEB_28,
        listName: String? = null
    ) = viewModelScope.launch {
        if (title.isBlank()) return@launch
        val dueAt = RecurrenceEngine.localStringToMillis(dueAtLocal, timeZone)
        val task = TaskEntity(
            id = UUID.randomUUID().toString(),
            itemId = null,
            title = title.trim(),
            details = null,
            dueAt = dueAt,
            isDone = false,
            createdAt = System.currentTimeMillis(),
            recurrence = recurrence.name,
            timeZone = timeZone,
            dueAtLocal = dueAtLocal,
            recurrenceAnchor = recurrenceAnchor ?: dueAtLocal,
            feb29Policy = feb29Policy.name,
            listName = listName
        )
        taskRepository.addTask(task)
        com.charles.pocketassistant.alarm.AlarmScheduler.schedule(appContext, task)
    }
}

// ── Calendar (round 20) ──────────────────────────────────────────────

/**
 * Round 20: ViewModel for the month Calendar view.
 *
 * Observes every task ([TaskRepository.observeAll]), keeps a displayed-month
 * cursor, and expands occurrences ONLY for the visible month plus a small
 * buffer via [CalendarOccurrenceExpander] (bounded expansion; 222+ tasks with
 * annual recurrences stay snappy). Undated tasks never appear; completed
 * tasks appear struck/dimmed.
 */
@HiltViewModel
class CalendarViewModel @Inject constructor(
    private val taskRepository: TaskRepository
) : ViewModel() {

    companion object {
        /** Days expanded on each side of the displayed month (timezone-drift buffer). */
        const val BUFFER_DAYS = 2
    }

    private val _state = MutableStateFlow(CalendarUiState())
    val state: StateFlow<CalendarUiState> = _state.asStateFlow()

    // Rebuild whenever the task set changes. observeAll is the reactive feed;
    // the expander is pure Kotlin and runs on Dispatchers.Default.
    private val tasksFlow = taskRepository.observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        viewModelScope.launch {
            tasksFlow.collect { list -> rebuild(list) }
        }
    }

    /**
     * Re-expand occurrences for the CURRENT cursor month. Runs on
     * Dispatchers.Default (the expander is pure Kotlin) so a 222-task set
     * never blocks the main thread.
     */
    private fun rebuild(list: List<TaskEntity>) {
        val zone = _state.value.zone
        val firstOfMonth = _state.value.cursor.withDayOfMonth(1)
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Default) {
            val (rangeStart, rangeEnd) = CalendarOccurrenceExpander.monthRange(
                month = firstOfMonth,
                bufferDays = BUFFER_DAYS,
                timeZone = zone
            )
            val byDay = CalendarOccurrenceExpander.expand(
                tasks = list,
                rangeStart = rangeStart,
                rangeEnd = rangeEnd,
                timeZone = zone
            )
            // Grid counts cover the DISPLAYED month only (buffer days excluded).
            val firstDay = firstOfMonth.withDayOfMonth(1)
            val lastDay = firstDay.plusMonths(1).minusDays(1)
            val gridCounts = byDay
                .filterKeys { it >= firstDay && it <= lastDay }
                .mapValues { e -> e.value.count { true } }
            val gridCountsByDay = gridCounts
                .mapKeys { e -> e.key.dayOfMonth }
            _state.update {
                it.copy(
                    tasks = list,
                    occurrencesByDay = byDay,
                    gridCounts = gridCountsByDay,
                    selectedDay = 0
                )
            }
        }
    }

    fun previousMonth() {
        _state.update { it.copy(cursor = it.cursor.minusMonths(1), selectedDay = 0) }
        rebuild(_state.value.tasks)
    }

    fun nextMonth() {
        _state.update { it.copy(cursor = it.cursor.plusMonths(1), selectedDay = 0) }
        rebuild(_state.value.tasks)
    }

    fun today() {
        _state.update {
            val now = LocalDate.now(it.zone)
            it.copy(
                cursor = now.withDayOfMonth(1),
                selectedDay = now.dayOfMonth
            )
        }
        rebuild(_state.value.tasks)
    }

    /** Toggle the day-selection; tapping the same day clears it. */
    fun selectDay(day: Int) {
        _state.update {
            it.copy(selectedDay = if (it.selectedDay == day) 0 else day)
        }
    }

    /** Occurrences for the selected day, sorted by wall time then title. */
    fun selectedOccurrences(): List<CalendarOccurrenceExpander.Occurrence> {
        val s = _state.value
        val day = s.selectedDay.takeIf { it > 0 } ?: return emptyList()
        val date = s.cursor.withDayOfMonth(day)
        return s.occurrencesByDay[date]
            ?.sortedWith(compareBy({ it.wallHour }, { it.wallMinute }, { it.title }))
            ?: emptyList()
    }

    data class CalendarUiState(
        val cursor: LocalDate = LocalDate.now(),
        val zone: ZoneId = ZoneId.systemDefault(),
        val locale: java.util.Locale = java.util.Locale.getDefault(),
        val tasks: List<TaskEntity> = emptyList(),
        /** day-of-month -> count of ALL occurrences that day (done included;
         *  buffer days excluded), matching what the day detail lists. */
        val gridCounts: Map<Int, Int> = emptyMap(),
        val occurrencesByDay: Map<LocalDate, List<CalendarOccurrenceExpander.Occurrence>> = emptyMap(),
        val selectedDay: Int = 0
    )
}

data class SettingsUiState(
    val aiMode: String = AiMode.LOCAL.name,
    val availableModels: List<LocalModelProfile> = ModelConfig.profiles,
    val selectedLocalModelId: String = ModelConfig.defaultProfile.id,
    val localModelInstalled: Boolean = false,
    val localModelVersion: String = "",
    val localModelPath: String = "",
    val localModelStorageMb: Long = 0,
    val localModelDownloadMessage: String = "",
    val localModelDownloadMessageResId: Int = 0,
    val localModelDownloadInProgress: Boolean = false,
    val localModelDownloadProgress: Int = 0,
    val modelDownloadAuthToken: String = "",
    val ollamaBaseUrl: String = "",
    val ollamaApiToken: String = "",
    val ollamaModelName: String = "",
    val ollamaRemoteModels: List<String> = emptyList(),
    val ollamaModelsLoading: Boolean = false,
    val allowSelfSignedCertificates: Boolean = false,
    val showPromptDebug: Boolean = false,
    val dataToolsMessage: String = "",
    val localModelSelfTestMessage: String = "",
    val localModelSelfTestRunning: Boolean = false,
    // Round 3: alarm settings
    val alarmEnabled: Boolean = true,
    val alarmSnoozeMinutes: Int = 10,
    val alarmSoundEnabled: Boolean = true,
    val alarmVibrationEnabled: Boolean = true,
    val alarmAutoStopMinutes: Int = 5,
    val alarmPermissionStatus: String = "unknown",
    val alarmPermissionHint: String = "",
    // Round-3b defect 5: live permission statuses for tappable rows.
    val notificationPermissionStatus: String = "unknown",
    val fullScreenIntentStatus: String = "unknown",
    // Round 11: user-level notification state (NotificationManagerCompat —
    // works on every API level, unlike the API 33+ checkSelfPermission row).
    // Drives the Alarms-section visibility warning when notifications are off.
    val notificationsEnabled: Boolean = true,
    // Round-14: whether the user has granted "display over other apps"
    // (SYSTEM_ALERT_WINDOW). Drives the overlay-grant button in the warning row.
    val overlayPermissionStatus: String = "unknown"
)

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    private val modelRepository: ModelRepository,
    private val ollamaRepositoryImpl: OllamaRepositoryImpl,
    private val localModelDownloadManager: LocalModelDownloadManager,
    private val localModelManager: LocalModelManager,
    private val dataMaintenanceRepository: DataMaintenanceRepository,
    private val localLlmEngine: LocalLlmEngine,
    private val updateRepository: UpdateRepository,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {
    private val settingsStore: com.charles.pocketassistant.data.datastore.SettingsStore =
        com.charles.pocketassistant.data.datastore.SettingsStore(appContext)
    private val _updateCheckState = MutableStateFlow<UpdateCheckUiState>(UpdateCheckUiState.Idle)
    val updateCheckState: StateFlow<UpdateCheckUiState> = _updateCheckState

    fun checkForUpdateNow() {
        _updateCheckState.value = UpdateCheckUiState.Checking
        viewModelScope.launch {
            val decision = updateRepository.checkForUpdate(force = true)
            _updateCheckState.value = when (decision) {
                is UpdateDecision.Available -> UpdateCheckUiState.Available(decision.release)
                UpdateDecision.Dismissed -> UpdateCheckUiState.UpToDate
                UpdateDecision.UpToDate -> UpdateCheckUiState.UpToDate
                UpdateDecision.CheckSkipped -> UpdateCheckUiState.Error
            }
        }
    }

    fun clearUpdateCheck() {
        _updateCheckState.value = UpdateCheckUiState.Idle
    }

    private val dataToolsState = MutableStateFlow("")
    private val downloadState = MutableStateFlow(Pair(false, 0))
    private val downloadMessageState = MutableStateFlow("")
    private val localSelfTestMessageState = MutableStateFlow("")
    private val localSelfTestRunningState = MutableStateFlow(false)
    private val ollamaRemoteModelsState = MutableStateFlow<List<String>>(emptyList())
    private val ollamaModelsLoadingState = MutableStateFlow(false)
    /** Bumped when the user returns from a system permission screen, so the
     *  Alarms section re-reads live permission state. */
    private val _permissionRefreshTick = MutableStateFlow(0)
    val permissionRefreshTick: StateFlow<Int> = _permissionRefreshTick.asStateFlow()
    val state = settingsRepository.settings
        .combine(dataToolsState) { s, dataToolsMessage -> s to dataToolsMessage }
        .combine(downloadState) { (s, dataToolsMessage), downloadState ->
            Triple(s, dataToolsMessage, downloadState)
        }
        .combine(downloadMessageState) { (s, dataToolsMessage, downloadState), downloadMessage ->
            (Triple(s, dataToolsMessage, downloadState)) to downloadMessage
        }
        .combine(localSelfTestMessageState) { (values, downloadMessage), selfTestMessage ->
            Triple(values, downloadMessage, selfTestMessage)
        }
        .combine(localSelfTestRunningState) { (values, downloadMessage, selfTestMessage), selfTestRunning ->
            val actualInstalled = modelRepository.isInstalled()
            val s = values.first
            val dataToolsMessage = values.second
            val downloadState = values.third
            // Round 5c defect 3: legacy installs persisted the raw English
            // "downloaded successfully" string with resId=0. Detect the pattern
            // at read time so the UI can show the localized resource instead.
            // The message is rewritten to just the display name so the format
            // arg passed to stringResource(download_success, displayName) is correct.
            val effectiveMessage = downloadMessage.ifBlank { s.localModelDownloadMessage }
            val effectiveResId = s.localModelDownloadMessageResId
            val legacyProfile = if (effectiveResId == 0 && effectiveMessage.isNotBlank()) {
                ModelConfig.profiles.firstOrNull { profile ->
                    effectiveMessage == "${profile.displayName} downloaded successfully."
                }
            } else null
            val finalMessage = if (legacyProfile != null) {
                legacyProfile.displayName
            } else {
                effectiveMessage
            }
            val finalResId = if (legacyProfile != null) {
                R.string.download_success
            } else {
                effectiveResId
            }
            SettingsUiState(
                aiMode = s.aiMode.name,
                selectedLocalModelId = s.selectedLocalModelId,
                localModelInstalled = actualInstalled,
                localModelVersion = s.localModelVersion,
                localModelPath = if (actualInstalled) localModelManager.modelPathOrEmpty() else "",
                localModelStorageMb = modelRepository.installedSizeMb(),
                localModelDownloadMessage = finalMessage,
                localModelDownloadMessageResId = finalResId,
                localModelDownloadInProgress = downloadState.first || s.localModelDownloadInProgress,
                localModelDownloadProgress = downloadState.second,
                modelDownloadAuthToken = s.modelDownloadAuthToken,
                ollamaBaseUrl = s.ollamaBaseUrl,
                ollamaApiToken = s.ollamaApiToken,
                ollamaModelName = s.ollamaModelName,
                allowSelfSignedCertificates = s.allowSelfSignedCertificates,
                showPromptDebug = s.showPromptDebug,
                dataToolsMessage = dataToolsMessage,
                localModelSelfTestMessage = selfTestMessage,
                localModelSelfTestRunning = selfTestRunning,
                alarmEnabled = s.alarmsEnabled,
                alarmSnoozeMinutes = s.alarmSnoozeMinutes,
                alarmSoundEnabled = s.alarmSoundEnabled,
                alarmVibrationEnabled = s.alarmVibrateEnabled,
                alarmPermissionStatus = readAlarmPermissionStatus(),
                alarmPermissionHint = readAlarmPermissionHint(),
                notificationPermissionStatus = readNotificationPermissionStatus(),
                fullScreenIntentStatus = readFullScreenIntentStatus(),
                notificationsEnabled = readNotificationsEnabled(),
                overlayPermissionStatus = readOverlayPermissionStatus()
            )
        }
        .combine(ollamaRemoteModelsState) { ui, models -> ui.copy(ollamaRemoteModels = models) }
        .combine(ollamaModelsLoadingState) { ui, loading -> ui.copy(ollamaModelsLoading = loading) }
        // Round-3c defect F.1: this combine used to be a no-op — it returned
        // `ui` unchanged, and StateFlow drops equal values, so bumping the
        // tick never re-emitted and the Alarms section kept showing stale
        // permission status after returning from a system screen. Now the
        // tick forces a fresh re-read of the four permission fields.
        .combine(_permissionRefreshTick) { ui, _ ->
            ui.copy(
                alarmPermissionStatus = readAlarmPermissionStatus(),
                alarmPermissionHint = readAlarmPermissionHint(),
                notificationPermissionStatus = readNotificationPermissionStatus(),
                fullScreenIntentStatus = readFullScreenIntentStatus(),
                notificationsEnabled = readNotificationsEnabled(),
                overlayPermissionStatus = readOverlayPermissionStatus()
            )
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SettingsUiState())
    private val _testMessage = MutableStateFlow("")
    val testMessage: StateFlow<String> = _testMessage

    fun onPermissionScreenReturned() {
        _permissionRefreshTick.value++
    }

    // Round-3c defect F.1: extracted permission readers so both the main
    // state build and the refresh-tick combine read the SAME live values
    // (previously the tick combine was a no-op and stale statuses stuck).
    private fun readAlarmPermissionStatus(): String =
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            if (appContext.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms()) "granted" else "denied"
        } else {
            "not_required"
        }

    private fun readAlarmPermissionHint(): String =
        if (android.os.Build.VERSION.SDK_INT >= 31 &&
            !appContext.getSystemService(android.app.AlarmManager::class.java).canScheduleExactAlarms()) {
            "Exact alarms are disabled. Alarms will use inexact timing. Tap to open alarm settings."
        } else {
            ""
        }

    private fun readNotificationPermissionStatus(): String =
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            if (appContext.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED) "granted" else "denied"
        } else {
            "not_required"
        }

    private fun readFullScreenIntentStatus(): String =
        if (android.os.Build.VERSION.SDK_INT >= 34) {
            val nm = appContext.getSystemService(android.app.NotificationManager::class.java)
            if (nm.canUseFullScreenIntent()) "granted" else "denied"
        } else {
            "not_required"
        }

    /** Round 11: user-level notification state on every API level (covers the
     *  API 33+ POST_NOTIFICATIONS runtime permission AND the user's
     *  notification toggle below that). Drives the Alarms-section warning. */
    private fun readNotificationsEnabled(): Boolean =
        androidx.core.app.NotificationManagerCompat.from(appContext).areNotificationsEnabled()

    /** Round-14: whether the user granted "display over other apps"
     *  (SYSTEM_ALERT_WINDOW). Drives the overlay-grant button in the
     *  warning row. */
    private fun readOverlayPermissionStatus(): String =
        if (android.provider.Settings.canDrawOverlays(appContext)) "granted" else "denied"

    init {
        viewModelScope.launch {
            localModelManager.reconcileInstallState()
        }
        observeDownloadState()
    }

    private fun observeDownloadState() {
        viewModelScope.launch {
            localModelDownloadManager.state.collect { download ->
                downloadState.value = download.inProgress to download.progress
                downloadMessageState.value = download.message
            }
        }
    }

    fun setLocal() = viewModelScope.launch { settingsRepository.update { it.copy(aiMode = AiMode.LOCAL) } }
    fun setOllama() = viewModelScope.launch { settingsRepository.update { it.copy(aiMode = AiMode.OLLAMA) } }
    fun setAuto() = viewModelScope.launch { settingsRepository.update { it.copy(aiMode = AiMode.AUTO) } }
    fun deleteModel() = viewModelScope.launch {
        localSelfTestMessageState.value = ""
        localModelDownloadManager.cancelAndDelete()
    }
    fun redownloadModel() = viewModelScope.launch {
        localSelfTestMessageState.value = ""
        localModelDownloadManager.startOrResume()
    }
    fun selectLocalModel(modelId: String) = viewModelScope.launch {
        if (state.value.selectedLocalModelId == modelId) return@launch
        localSelfTestMessageState.value = ""
        localModelDownloadManager.cancelAndDelete()
        settingsRepository.update {
            it.copy(
                selectedLocalModelId = modelId,
                localModelDownloadComplete = false
            )
        }
    }
    fun updateModelDownloadAuthToken(v: String) = viewModelScope.launch {
        settingsRepository.update { it.copy(modelDownloadAuthToken = v.trim()) }
    }
    fun updateBaseUrl(v: String) = viewModelScope.launch { settingsRepository.update { it.copy(ollamaBaseUrl = v) } }
    fun updateOllamaApiToken(v: String) = viewModelScope.launch { settingsRepository.update { it.copy(ollamaApiToken = v.trim()) } }
    fun updateModelName(v: String) = viewModelScope.launch { settingsRepository.update { it.copy(ollamaModelName = v) } }
    fun toggleSelfSigned(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.update { it.copy(allowSelfSignedCertificates = enabled) }
    }
    fun togglePromptDebug(enabled: Boolean) = viewModelScope.launch {
        settingsRepository.update { it.copy(showPromptDebug = enabled) }
    }

    // --- Round 3: alarm settings ---

    fun setAlarmsEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsStore.setAlarmsEnabled(enabled)
        // Round-3b defect 7: keep AlarmManager in sync with the setting.
        // Off -> cancel every open task's alarm. On -> reschedule all.
        // Round-3c defect B: also cancel legacy ReminderReceiver alarms.
        val db = com.charles.pocketassistant.di.AppModule.instance(appContext)
        val tasks = db.taskDao().getAllOpenWithDue()
        if (!enabled) {
            for (task in tasks) {
                com.charles.pocketassistant.alarm.AlarmScheduler.cancel(appContext, task.id)
            }
            // Round-3c defect B: cancel legacy ReminderReceiver alarms too.
            val reminderScheduler = com.charles.pocketassistant.util.ReminderScheduler(appContext)
            for (task in tasks) {
                val reminderId = java.util.UUID.nameUUIDFromBytes(
                    ("import:${task.id}:default").toByteArray()
                ).toString()
                reminderScheduler.cancel(reminderId)
            }
            android.util.Log.i("SettingsViewModel", "Alarms disabled; cancelled all open task alarms (both receivers)")
        } else {
            com.charles.pocketassistant.alarm.AlarmScheduler.rescheduleAll(appContext)
        }
    }

    fun setAlarmSoundEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsStore.setAlarmSoundEnabled(enabled)
    }

    fun setAlarmVibrateEnabled(enabled: Boolean) = viewModelScope.launch {
        settingsStore.setAlarmVibrateEnabled(enabled)
    }

    fun setAlarmSnoozeMinutes(minutes: Int) = viewModelScope.launch {
        settingsStore.setAlarmSnoozeMinutes(minutes)
    }
    fun refreshOllamaModels() = viewModelScope.launch {
        val s = settingsRepository.settings.first()
        if (s.ollamaBaseUrl.isBlank()) {
            ollamaRemoteModelsState.value = emptyList()
            return@launch
        }
        ollamaModelsLoadingState.value = true
        val result = ollamaRepositoryImpl.testConnection()
        ollamaModelsLoadingState.value = false
        if (result.isSuccess) {
            val models = result.getOrNull().orEmpty()
            ollamaRemoteModelsState.value = models
            ollamaRepositoryImpl.applyDefaultOllamaModelIfNeeded(models)
        } else {
            ollamaRemoteModelsState.value = emptyList()
        }
    }

    fun testOllama() = viewModelScope.launch {
        val s = settingsRepository.settings.first()
        if (s.ollamaBaseUrl.isBlank()) {
            _testMessage.value = "Enter a base URL first."
            return@launch
        }
        ollamaModelsLoadingState.value = true
        val result = ollamaRepositoryImpl.testConnection()
        ollamaModelsLoadingState.value = false
        if (result.isSuccess) {
            val models = result.getOrNull().orEmpty()
            ollamaRemoteModelsState.value = models
            ollamaRepositoryImpl.applyDefaultOllamaModelIfNeeded(models)
            _testMessage.value = "Connected. Found ${models.size} model(s)."
        } else {
            ollamaRemoteModelsState.value = emptyList()
            _testMessage.value = "Connection failed: ${result.exceptionOrNull()?.message}"
        }
    }
    fun runLocalModelSelfTest() = viewModelScope.launch {
        localSelfTestRunningState.value = true
        localSelfTestMessageState.value = localLlmEngine.selfTest()
        localSelfTestRunningState.value = false
    }
    fun addDemoData() = viewModelScope.launch {
        dataToolsState.value = dataMaintenanceRepository.addDemoData()
    }
    fun clearLocalData() = viewModelScope.launch {
        // Round-3: cancel every pending alarm before wiping the database —
        // clearAllTables() removes the task rows, so afterwards we can no
        // longer enumerate which task ids had alarms armed.
        val db = com.charles.pocketassistant.di.AppModule.instance(appContext)
        for (task in db.taskDao().getAll()) {
            com.charles.pocketassistant.alarm.AlarmScheduler.cancel(appContext, task.id)
        }
        dataToolsState.value = dataMaintenanceRepository.clearAllLocalData()
    }
}

data class HandwritingUiState(
    val recognizedText: String = "",
    val recognizing: Boolean = false,
    val error: String = ""
)

@HiltViewModel
class HandwritingViewModel @Inject constructor(
    private val digitalInkEngine: com.charles.pocketassistant.ml.DigitalInkEngine
) : ViewModel() {
    private val _state = MutableStateFlow(HandwritingUiState())
    val state: StateFlow<HandwritingUiState> = _state

    private val collectedStrokes = mutableListOf<com.google.mlkit.vision.digitalink.recognition.Ink.Stroke>()

    fun addStroke(points: List<androidx.compose.ui.geometry.Offset>) {
        val strokeBuilder = com.google.mlkit.vision.digitalink.recognition.Ink.Stroke.builder()
        val baseTime = System.currentTimeMillis()
        for ((i, point) in points.withIndex()) {
            strokeBuilder.addPoint(
                com.google.mlkit.vision.digitalink.recognition.Ink.Point.create(
                    point.x, point.y, baseTime + i
                )
            )
        }
        collectedStrokes.add(strokeBuilder.build())
    }

    fun clearStrokes() {
        collectedStrokes.clear()
        _state.value = HandwritingUiState()
    }

    fun recognize() {
        if (collectedStrokes.isEmpty()) return
        _state.value = _state.value.copy(recognizing = true, error = "")
        viewModelScope.launch {
            runCatching {
                val inkBuilder = com.google.mlkit.vision.digitalink.recognition.Ink.builder()
                for (stroke in collectedStrokes) inkBuilder.addStroke(stroke)
                digitalInkEngine.recognize(inkBuilder.build())
            }.onSuccess { text ->
                _state.value = _state.value.copy(
                    recognizedText = text,
                    recognizing = false,
                    error = if (text.isBlank()) "Could not recognize handwriting." else ""
                )
            }.onFailure { e ->
                _state.value = _state.value.copy(
                    recognizing = false,
                    error = e.message ?: "Recognition failed."
                )
            }
        }
    }
}

// ── Premium / Play Billing (round 6b) ────────────────────────────────

/** UI state for the premium screen. Prices come ONLY from Play (ProductOffer). */
data class PremiumUiState(
    val productsLoaded: Boolean = false,
    /** Play-sourced formatted price for the monthly subscription (never hardcoded). */
    val subscriptionPrice: String = "",
    /** Play-sourced formatted price for the lifetime product. */
    val lifetimePrice: String = "",
    val entitlement: EntitlementDecision = EntitlementDecision(EntitlementKind.NONE, false, true),
    val busy: Boolean = false,
    val message: String = "",
    /** Subscribed users who tap lifetime see the cancel-sub copy first. */
    val showCancelSubNotice: Boolean = false,
)

@HiltViewModel
class PremiumViewModel @Inject constructor(
    private val repository: BillingRepository,
    private val entitlementManager: EntitlementManager,
    private val settingsRepository: SettingsRepository,
) : ViewModel() {

    private val _state = MutableStateFlow(PremiumUiState())
    val state: StateFlow<PremiumUiState> = _state.asStateFlow()

    /** Set by the purchase/restore flow, read by the screen to show a localized string. */
    private var pendingMessageKind: PendingMessageKind? = null

    private enum class PendingMessageKind { NONE, RESTORED, EMPTY, PARTIAL, THANKS }

    init {
        load()
    }

    init {
        // Prime the entitlement state from cache at startup (never throws).
        viewModelScope.launch { runCatching { entitlementManager.cachedDecision() } }
    }

    fun load() {
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = "")
            runCatching {
                val offers = repository.queryProducts()
                val sub = offers.firstOrNull { it.productId == Products.SUBSCRIPTION }
                val lifetime = offers.firstOrNull { it.productId == Products.LIFETIME }
                val decision = entitlementManager.refreshIfNeeded()
                _state.value = PremiumUiState(
                    productsLoaded = sub != null || lifetime != null,
                    subscriptionPrice = sub?.formattedPrice.orEmpty(),
                    lifetimePrice = lifetime?.formattedPrice.orEmpty(),
                    entitlement = decision,
                    busy = false,
                    message = "",
                )
            }.onFailure {
                // Round 8 fix: background query failure should NOT show "Purchase failed" message.
                // Only user actions (purchase/restore) should surface error messages.
                // Background query failure → only "Prices unavailable" state (no message).
                _state.value = _state.value.copy(
                    busy = false,
                    message = "",
                    productsLoaded = false,
                    subscriptionPrice = "",
                    lifetimePrice = ""
                )
            }
        }
    }

    fun buySubscription(activity: Activity) {
        purchase(activity, Products.SUBSCRIPTION)
    }

    fun buyLifetime(activity: Activity) {
        // Lifetime owners never see the monthly offer; a subscriber who taps
        // lifetime gets the cancel-sub notice before the purchase flow opens.
        val snapshot = _state.value.entitlement
        if (snapshot.kind == EntitlementKind.SUBSCRIBER || snapshot.kind == EntitlementKind.EXPIRED_GRACE) {
            _state.value = _state.value.copy(showCancelSubNotice = true)
            return
        }
        purchase(activity, Products.LIFETIME)
    }

    fun dismissCancelSubNotice() {
        _state.value = _state.value.copy(showCancelSubNotice = false)
    }

    fun restore() {
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = "")
            runCatching {
                val purchases = repository.queryPurchases().purchases
                // force=true: a restore must answer from a FRESH query, not a
                // possibly-stale cache (e.g. poisoned by a failed query).
                val decision = entitlementManager.refreshIfNeeded(force = true)
                val acked = entitlementManager.acknowledgePending()
                pendingMessageKind = when {
                    purchases.isEmpty() -> PendingMessageKind.EMPTY
                    !acked -> PendingMessageKind.PARTIAL
                    else -> PendingMessageKind.RESTORED
                }
                _state.value = _state.value.copy(
                    entitlement = decision,
                    busy = false,
                    message = "",
                )
            }.onFailure {
                _state.value = _state.value.copy(busy = false, message = it.message ?: "")
            }
        }
    }

    private fun purchase(activity: Activity, productId: String) {
        viewModelScope.launch {
            _state.value = _state.value.copy(busy = true, message = "")
            val outcome = runCatching { repository.launchPurchase(activity, productId) }
                .getOrElse { _state.value.copy(busy = false, message = it.message ?: ""); return@launch }
            when (outcome) {
                is BillingOutcome.Purchased -> {
                    // force=true: after a purchase the fresh query must be
                    // applied even if the cache looks "verified".
                    val decision = entitlementManager.refreshIfNeeded(force = true)
                    entitlementManager.acknowledgePending()
                    pendingMessageKind = PendingMessageKind.THANKS
                    _state.value = _state.value.copy(
                        entitlement = decision,
                        busy = false,
                        message = "",
                    )
                }
                is BillingOutcome.UserCanceled -> {
                    _state.value = _state.value.copy(busy = false, message = "")
                }
                is BillingOutcome.Error -> {
                    _state.value = _state.value.copy(busy = false, message = outcome.message)
                }
            }
        }
    }

    /** Consumed by the screen: returns the localized message for the last outcome, once. */
    fun consumePendingMessage(): Int {
        val kind = pendingMessageKind
        pendingMessageKind = null
        return when (kind) {
            PendingMessageKind.RESTORED -> R.string.premium_restore_done
            PendingMessageKind.EMPTY -> R.string.premium_restore_empty
            PendingMessageKind.PARTIAL -> R.string.premium_restore_done
            PendingMessageKind.THANKS -> R.string.premium_thanks
            null, PendingMessageKind.NONE -> 0
        }
    }
}

// ── Rewards ─────────────────────────────────────────────────────────

data class RewardTier(
    val credits: Int,
    val hours: Int,
    val label: String
)

@HiltViewModel
class RewardsViewModel @Inject constructor(
    private val settingsRepository: SettingsRepository,
    val adManager: AdManager,
    private val entitlementManager: EntitlementManager,
) : ViewModel() {

    companion object {
        val TIERS = listOf(
            RewardTier(1, 1, "1 hour"),
            RewardTier(3, 3, "3 hours"),
            RewardTier(6, 6, "6 hours")
        )
    }

    val settings = settingsRepository.settings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), com.charles.pocketassistant.data.datastore.UserSettings())

    val rewardedReady = adManager.rewardedReady

    init {
        // Prime the cached entitlement decision at startup (never throws).
        viewModelScope.launch { runCatching { entitlementManager.refreshIfNeeded() } }
    }

    /** Entitlement state (round 6b checklist E): premium users get honest copy. */
    val entitlement = entitlementManager.state

    private val _snackbar = MutableStateFlow("")
    val snackbar: StateFlow<String> = _snackbar

    fun clearSnackbar() { _snackbar.value = "" }

    fun onRewardEarned() {
        viewModelScope.launch {
            settingsRepository.update { it.copy(rewardCredits = it.rewardCredits + 1) }
            _snackbar.value = "You earned 1 credit!"
        }
    }

    fun redeemTier(tier: RewardTier) {
        viewModelScope.launch {
            val current = settings.value
            if (current.rewardCredits < tier.credits) {
                _snackbar.value = "Not enough credits"
                return@launch
            }
            val now = System.currentTimeMillis()
            val currentEnd = if (current.adFreeUntil > now) current.adFreeUntil else now
            val newEnd = currentEnd + tier.hours * 3_600_000L
            settingsRepository.update {
                it.copy(
                    rewardCredits = it.rewardCredits - tier.credits,
                    adFreeUntil = newEnd
                )
            }
            _snackbar.value = "Ads disabled for ${tier.label}!"
        }
    }

    fun retryLoadRewarded() {
        adManager.loadRewarded()
    }
}

/**
 * ViewModel for import/export operations.
 * Exposes TaskRepository for SAF-based file operations.
 */
@HiltViewModel
class ImportExportViewModel @Inject constructor(
    val repository: TaskRepository,
    private val reminderScheduler: ReminderScheduler,
    @dagger.hilt.android.qualifiers.ApplicationContext private val appContext: android.content.Context
) : ViewModel() {
    // Repository is exposed directly for file operations in ImportExportScreen

    /**
     * Schedules reminders for every imported open task with a future due time
     * (Round-2c DEFECT 5, round-2d defect 5). Called after a successful import
     * commit with the COMMITTED entities (real stored ids).
     *
     * Reminder ids are deterministic: a UUIDv5-style name UUID derived from the
     * task id and reminder kind. Re-importing the same file therefore replaces
     * the same alarms instead of stacking duplicates, and the id survives
     * process death (it is not a random value).
     */
    fun scheduleRemindersForImported(tasks: List<TaskEntity>) {
        val now = System.currentTimeMillis()
        for (t in tasks) {
            val due = t.dueAt ?: continue
            if (t.isDone) continue
            // Legacy in-app reminder path keeps its future-only guard (it has
            // no recurrence model); the alarm path below handles every open
            // task, including past-due recurring ones (round-3b defect 3).
            if (due > now) {
                try {
                    reminderScheduler.schedule(
                        reminderId = importedReminderId(t.id, "default"),
                        title = t.title,
                        remindAt = due
                    )
                } catch (_: Exception) { }
            }
            // Round-3b defect 3: sync() re-reads the row and arms whichever
            // occurrence nextAlarmTime() computes — future due, or the next
            // recurring occurrence after now for past-due recurring tasks.
            viewModelScope.launch {
                try {
                    com.charles.pocketassistant.alarm.AlarmScheduler.sync(appContext, t.id)
                } catch (_: Exception) { }
            }
        }
    }

    companion object {
        /**
         * Deterministic reminder id for an imported task: same task id + kind
         * always yields the same id (round-2d defect 5).
         */
        fun importedReminderId(taskId: String, kind: String): String =
            java.util.UUID.nameUUIDFromBytes(
                ("import:${taskId}:${kind}").toByteArray()
            ).toString()
    }
}
