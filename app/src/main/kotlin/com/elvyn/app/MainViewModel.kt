package com.elvyn.app

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.elvyn.core.agent.BuiltInSkills
import com.elvyn.core.agent.ContextAssembler
import com.elvyn.core.agent.PlannedAgentStep
import com.elvyn.core.common.ActionReceipt
import com.elvyn.core.common.AgentStep
import com.elvyn.core.common.AgentTask
import com.elvyn.core.common.AgentTaskState
import com.elvyn.core.common.ApprovalRequest
import com.elvyn.core.common.ApprovalStatus
import com.elvyn.core.common.AuditEvent
import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.Conversation
import com.elvyn.core.common.DecisionRecord
import com.elvyn.core.common.DocumentRecord
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.HardwareTopologySnapshot
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryRevision
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.common.ModelResidencyRecord
import com.elvyn.core.common.ModelVerificationState
import com.elvyn.core.common.NetworkAuditEntry
import com.elvyn.core.common.NetworkPurpose
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.common.PersonaMood
import com.elvyn.core.common.Project
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.RuntimeMemorySnapshot
import com.elvyn.core.common.SkillManifest
import com.elvyn.core.common.ToolCallRequest
import com.elvyn.core.common.ToolDefinition
import com.elvyn.core.common.WorkMode
import com.elvyn.core.inference.EngineLoadConfig
import com.elvyn.core.inference.InferenceState
import com.elvyn.core.inference.LifecycleTransitionEvent
import com.elvyn.core.inference.LoadedModelRuntimeInfo
import com.elvyn.core.memory.ForgetMatch
import com.elvyn.core.memory.ForgetMatcher
import com.elvyn.core.memory.ForgetRequestOutcome
import com.elvyn.core.memory.ProcessOutcome
import com.elvyn.core.memory.isForgetRequest
import com.elvyn.core.models.ModeModel
import com.elvyn.core.models.ModelCatalog
import com.elvyn.core.models.TransferProgress
import com.elvyn.core.models.WorkModes
import com.elvyn.core.security.ExportCrypto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URL

data class ElvynUiState(
    val isInitializing: Boolean = true,
    val initError: String? = null,
    val projects: List<Project> = emptyList(),
    val activeProjectId: String? = null,
    val conversations: List<Conversation> = emptyList(),
    val showArchivedConversations: Boolean = false,
    val activeConversationId: String? = null,
    val composerDraft: String = "",
    val messages: List<ChatMessage> = emptyList(),
    val searchResults: List<ChatMessage> = emptyList(),
    val memories: List<MemoryRecord> = emptyList(),
    val forgetMatches: Map<String, List<ForgetMatch>> = emptyMap(),
    val selectedMemoryRevisions: List<MemoryRevision> = emptyList(),
    val projectDecisions: List<DecisionRecord> = emptyList(),
    val documents: List<DocumentRecord> = emptyList(),
    val installedModels: List<InstalledModel> = emptyList(),
    val catalog: List<ModelCatalogEntry> = ModelCatalog.entries,
    val skills: List<SkillManifest> = emptyList(),
    val tools: List<ToolDefinition> = emptyList(),
    val approvals: List<ApprovalRequest> = emptyList(),
    val actionReceipts: List<ActionReceipt> = emptyList(),
    val agentTasks: List<AgentTask> = emptyList(),
    val auditEvents: List<AuditEvent> = emptyList(),
    val networkAuditEvents: List<NetworkAuditEntry> = emptyList(),
    val inferenceState: InferenceState = InferenceState.UNLOADED,
    val loadedModel: LoadedModelRuntimeInfo? = null,
    val evictedRecord: ModelResidencyRecord? = null,
    val lifecycleHistory: List<LifecycleTransitionEvent> = emptyList(),
    val isGenerating: Boolean = false,
    val streamingConversationId: String? = null,
    val streamingPlaceholderMessageId: String? = null,
    val onboardingCompleted: Boolean? = null,
    val strictOfflineMode: Boolean = true,
    val autoMemoryCapture: Boolean = true,
    val defaultSettings: GenerationSettings = GenerationSettings(),
    val transferProgress: TransferProgress? = null,
    val transferLabel: String? = null,
    val availableStorageBytes: Long = 0L,
    val storageUsageByDir: Map<String, Long> = emptyMap(),
    val memorySnapshot: RuntimeMemorySnapshot = RuntimeMemorySnapshot(),
    val hardwareTopology: HardwareTopologySnapshot? = null,
    val currentRssMb: Long = 0L,
    val peakRssMb: Long = 0L,
    val nativeAvailable: Boolean = false,
    val nativeSystemInfo: String = "",
    val dbIntegrity: String = "pending",
    val lastResetReport: FactoryResetReport? = null,
    val isResetting: Boolean = false,
    val mood: PersonaMood = PersonaMood.SLEEPY,
    val statusBanner: String? = null,
    val errorBanner: String? = null,
    /** Mode of the open chat, or null for a chat that uses whichever model is loaded. */
    val activeMode: WorkMode? = null,
    /** The user's own model per mode, by installed model id. A missing entry means the mode's default model. */
    val chosenModeModels: Map<WorkMode, String> = emptyMap(),
    /** The mode whose model is being loaded for a message that was just sent. */
    val loadingMode: WorkMode? = null,
    /** Set when a message could not be sent because its mode's model is not on this device. */
    val modeDownloadRequest: ModelCatalogEntry? = null,
) {
    fun modelFor(mode: WorkMode): ModeModel =
        WorkModes.resolve(mode, chosenModeModels[mode], installedModels, loadedModel?.modelId)
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ElvynApplication
    private val settingsJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(ElvynUiState())
    val state: StateFlow<ElvynUiState> = _state.asStateFlow()

    @Volatile
    private var containerRef: ElvynContainer? = null
    private var containerObserverJobs = mutableListOf<Job>()
    private var transferJob: Job? = null

    init {
        viewModelScope.launch {
            app.containerState.collect { initState ->
                when (initState) {
                    ContainerInitState.Initializing -> {
                        detachContainerObservers()
                        containerRef = null
                        _state.update {
                            it.copy(isInitializing = true, initError = null)
                        }
                    }
                    is ContainerInitState.Failed -> {
                        detachContainerObservers()
                        containerRef = null
                        _state.update {
                            it.copy(isInitializing = false, initError = initState.message)
                        }
                    }
                    is ContainerInitState.Ready -> {
                        attachContainer(initState.container)
                    }
                }
            }
        }
    }

    private fun detachContainerObservers() {
        containerObserverJobs.forEach { it.cancel() }
        containerObserverJobs.clear()
    }

    private fun attachContainer(c: ElvynContainer) {
        if (containerRef === c) return
        detachContainerObservers()
        containerRef = c

        containerObserverJobs += viewModelScope.launch {
            c.inferenceCoordinator.state.collect { infState ->
                _state.update { s ->
                    val mood = when (infState) {
                        InferenceState.UNLOADED, InferenceState.EVICTED_BY_SYSTEM -> PersonaMood.SLEEPY
                        InferenceState.LOADING, InferenceState.RESTORING, InferenceState.PREFILLING -> PersonaMood.CURIOUS
                        InferenceState.GENERATING -> PersonaMood.FOCUSED
                        InferenceState.ERROR -> PersonaMood.WORRIED
                        InferenceState.READY_RESIDENT, InferenceState.BACKGROUND_RESIDENT, InferenceState.UNLOADING ->
                            if (s.errorBanner != null) PersonaMood.WORRIED else PersonaMood.IDLE
                    }
                    s.copy(inferenceState = infState, mood = mood)
                }
            }
        }
        containerObserverJobs += viewModelScope.launch {
            c.inferenceCoordinator.loadedModel.collect { info ->
                _state.update { it.copy(loadedModel = info) }
            }
        }
        containerObserverJobs += viewModelScope.launch {
            c.inferenceCoordinator.evictedRecord.collect { ev ->
                _state.update { it.copy(evictedRecord = ev) }
            }
        }
        containerObserverJobs += viewModelScope.launch {
            c.inferenceCoordinator.lifecycleHistory.collect { hist ->
                _state.update { it.copy(lifecycleHistory = hist) }
            }
        }
        containerObserverJobs += viewModelScope.launch {
            c.generationController.state.collect { gen ->
                _state.update {
                    it.copy(
                        isGenerating = gen.isGenerating,
                        streamingConversationId = gen.conversationId,
                        streamingPlaceholderMessageId = gen.placeholderMessageId,
                    )
                }
            }
        }

        // Load lightweight persisted settings first so Onboarding vs Chat appears immediately.
        viewModelScope.launch(Dispatchers.IO) {
            val repo = c.repository
            val rawSettings = repo.getSetting("default_gen_settings", "")
            val restoredSettings = if (rawSettings.isNotBlank()) {
                try { settingsJson.decodeFromString<GenerationSettings>(rawSettings) } catch (_: Exception) { GenerationSettings() }
            } else {
                GenerationSettings()
            }
            val completedOnboarding = repo.getSetting("onboarding_completed", "false").toBooleanStrictOrNull() ?: false
            val savedDraft = repo.getSetting("composer_draft", "")
            // Before the first message can be sent, so no prompt uses an entry saved by mistake (AUD-002).
            val reopened = c.memoryEngine.reopenWronglySavedForgetRequests()
            _state.update {
                it.copy(
                    statusBanner = if (reopened > 0) {
                        "$reopened Forget request(s) had been saved by mistake. Open Memory to finish them."
                    } else it.statusBanner,
                    isInitializing = false,
                    initError = null,
                    defaultSettings = restoredSettings,
                    onboardingCompleted = completedOnboarding,
                    composerDraft = savedDraft,
                )
            }
            refreshAll()
            // Defer heavier diagnostics probes off the first interactive frame.
            val integrity = repo.integrityCheck().getOrNull() ?: "error"
            _state.update { it.copy(dbIntegrity = integrity) }
        }
    }

    fun retryInitialization() {
        app.initializeContainerAsync()
    }

    // --- Frame-synchronized streaming drain (called via withFrameNanos in ChatScreen) ---

    fun hasDirtyStreamingFrame(): Boolean = containerRef?.generationController?.hasDirtyFrame() == true

    fun peekStreamingFrame(): Pair<String, String> =
        containerRef?.generationController?.peekLiveText() ?: ("" to "")

    fun drainStreamingFrame(): Pair<String, String> =
        containerRef?.generationController?.drainLiveText() ?: ("" to "")

    fun refreshAll() {
        val c = containerRef ?: return
        val repo = c.repository
        viewModelScope.launch(Dispatchers.IO) {
            val s = _state.value
            val activeProj = s.activeProjectId
            val projects = repo.listProjects()
            val conversations = repo.listConversations(
                projectId = activeProj,
                filterByProject = activeProj != null,
                includeArchived = s.showArchivedConversations,
            )
            val convId = s.activeConversationId?.takeIf { id -> conversations.any { it.id == id } }
                ?: conversations.firstOrNull()?.id
            val messages = convId?.let { repo.getActiveBranchMessages(it) }.orEmpty()
            val memories = repo.listMemories()
            val forgetMatches = memories
                .filter { it.isForgetRequest && it.status == MemoryStatus.PENDING_REVIEW }
                .associate { it.id to ForgetMatcher.find(it, memories) }
            val decisions = repo.listDecisionsForProject(activeProj)
            val docs = repo.listDocuments(activeProj, filterByProject = activeProj != null)
            val models = repo.listInstalledModels()
            val autoCap = repo.getSetting("auto_memory_capture", "true").toBooleanStrictOrNull() ?: true
            val activeMode = convId?.let { repo.getConversation(it) }?.generationSettings?.workMode
            val chosenModeModels = WorkMode.entries.mapNotNull { mode ->
                repo.getSetting(modeModelKey(mode), "").takeIf { it.isNotBlank() }?.let { mode to it }
            }.toMap()
            val memSnap = c.captureMemorySnapshot()

            _state.update {
                it.copy(
                    chosenModeModels = chosenModeModels,
                    activeMode = activeMode,
                    projects = projects,
                    conversations = conversations,
                    activeConversationId = convId,
                    messages = messages,
                    memories = memories,
                    forgetMatches = forgetMatches,
                    projectDecisions = decisions,
                    documents = docs,
                    installedModels = models,
                    skills = repo.listSkillManifests(),
                    tools = c.toolExecutor.listDefinitions(),
                    approvals = repo.listApprovals(),
                    actionReceipts = repo.listActionReceipts(),
                    agentTasks = repo.listAgentTasks(),
                    auditEvents = repo.listAuditEvents(),
                    networkAuditEvents = c.offlinePolicy.recentAuditEvents(),
                    strictOfflineMode = c.offlinePolicy.strictOfflineMode,
                    autoMemoryCapture = autoCap,
                    availableStorageBytes = c.modelStorage.availableStorageBytes(),
                    memorySnapshot = memSnap,
                    currentRssMb = memSnap.vmRssMb,
                    peakRssMb = memSnap.vmHwmMb,
                    nativeAvailable = c.inferenceCoordinator.isNativeAvailable,
                )
            }
        }
    }

    /**
     * Populates Diagnostics-only measurements (CPU topology, native flags, storage directory sizes)
     * lazily when Settings/Diagnostics opens so cold start stays fast.
     */
    fun refreshDiagnostics() {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val memSnap = c.captureMemorySnapshot()
            val topo = c.inferenceCoordinator.hardwareTopology()
            val sysInfo = c.inferenceCoordinator.systemInfo()
            val usage = c.modelStorage.storageUsageByDirectory()
            _state.update {
                it.copy(
                    memorySnapshot = memSnap,
                    currentRssMb = memSnap.vmRssMb,
                    peakRssMb = memSnap.vmHwmMb,
                    hardwareTopology = topo,
                    nativeAvailable = c.inferenceCoordinator.isNativeAvailable,
                    nativeSystemInfo = sysInfo,
                    storageUsageByDir = usage,
                    availableStorageBytes = c.modelStorage.availableStorageBytes(),
                )
            }
        }
    }

    fun completeOnboarding() {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.repository.setSetting("onboarding_completed", "true")
            _state.update { it.copy(onboardingCompleted = true) }
        }
    }

    fun openOnboarding() {
        _state.update { it.copy(onboardingCompleted = false) }
    }

    fun runIntegrityCheck() {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val res = c.repository.integrityCheck().getOrNull() ?: "error"
            _state.update { it.copy(dbIntegrity = res, statusBanner = "SQLCipher integrity check: $res") }
            refreshDiagnostics()
        }
    }

    fun clearBanners() {
        _state.update { it.copy(statusBanner = null, errorBanner = null) }
    }

    fun dismissEvictionNotice() {
        containerRef?.inferenceCoordinator?.dismissEvictionNotice()
    }

    fun updateComposerDraft(text: String) {
        _state.update { it.copy(composerDraft = text) }
        val c = containerRef ?: return
        if (text.length <= 8000) {
            viewModelScope.launch(Dispatchers.IO) {
                try { c.repository.setSetting("composer_draft", text) } catch (_: Exception) {}
            }
        }
    }

    // --- Projects ---

    fun selectProject(projectId: String?) {
        _state.update { it.copy(activeProjectId = projectId, activeConversationId = null, activeMode = null) }
        refreshAll()
    }

    fun createProject(name: String, description: String, instructions: String) {
        val c = containerRef ?: return
        if (name.isBlank()) {
            _state.update { it.copy(errorBanner = "Project name cannot be empty.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val now = c.clock.nowMs()
            val proj = Project(c.idGenerator.newId("proj"), name.trim(), description.trim(), instructions.trim(), now, now)
            when (val res = c.repository.createProject(proj)) {
                is ElvynResult.Ok -> {
                    _state.update { it.copy(activeProjectId = proj.id, statusBanner = "Created project '${proj.name}'.") }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun updateProjectInstructions(projectId: String, instructions: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = c.repository.updateProjectInstructions(projectId, instructions)) {
                is ElvynResult.Ok -> {
                    _state.update { it.copy(statusBanner = "Saved instructions (rev ${res.value.revision}).") }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun deleteProject(projectId: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.repository.deleteProject(projectId)
            if (_state.value.activeProjectId == projectId) {
                _state.update { it.copy(activeProjectId = null, activeConversationId = null, activeMode = null) }
            }
            refreshAll()
        }
    }

    // --- Conversations & Streaming Chat ---

    /** A new chat keeps the mode of the chat it was started from; the mode can be changed until the first message. */
    fun newConversation() = startConversation(_state.value.activeMode)

    private fun startConversation(mode: WorkMode?) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val now = c.clock.nowMs()
            val s = _state.value
            val conv = Conversation(
                id = c.idGenerator.newId("conv"),
                projectId = s.activeProjectId,
                title = "New conversation",
                modelId = s.loadedModel?.modelId,
                generationSettings = WorkModes.settingsFor(mode, s.defaultSettings),
                createdAtMs = now,
                updatedAtMs = now,
            )
            c.repository.upsertConversation(conv)
            _state.update { it.copy(activeConversationId = conv.id, messages = emptyList(), activeMode = mode) }
            refreshAll()
        }
    }

    /** Sets the mode of an empty chat. A chat that already has messages keeps its mode, so this starts a new one. */
    fun chooseMode(mode: WorkMode?) {
        val c = containerRef ?: return
        val convId = _state.value.activeConversationId
        if (convId == null || _state.value.messages.isNotEmpty()) {
            startConversation(mode)
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            val conv = c.repository.getConversation(convId) ?: return@launch
            // Read again here: a message may have been sent since the tap.
            if (c.repository.getActiveBranchMessages(convId).isNotEmpty()) return@launch
            c.repository.upsertConversation(
                conv.copy(
                    generationSettings = WorkModes.settingsFor(mode, _state.value.defaultSettings),
                    updatedAtMs = c.clock.nowMs(),
                ),
            )
            _state.update { if (it.activeConversationId == convId) it.copy(activeMode = mode) else it }
            refreshAll()
        }
    }

    /** Null returns the mode to its default model. */
    fun setModeModel(mode: WorkMode, modelId: String?) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.repository.setSetting(modeModelKey(mode), modelId.orEmpty())
            refreshAll()
        }
    }

    fun dismissModeDownload() {
        _state.update { it.copy(modeDownloadRequest = null) }
    }

    private fun modeModelKey(mode: WorkMode) = "mode_model_${mode.name.lowercase()}"

    fun selectConversation(conversationId: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val msgs = c.repository.getActiveBranchMessages(conversationId)
            val mode = c.repository.getConversation(conversationId)?.generationSettings?.workMode
            _state.update { it.copy(activeConversationId = conversationId, messages = msgs, activeMode = mode) }
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        val c = containerRef ?: return
        if (newTitle.isBlank()) {
            _state.update { it.copy(errorBanner = "Conversation title cannot be empty.") }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = c.repository.renameConversation(conversationId, newTitle)) {
                is ElvynResult.Ok -> {
                    _state.update { it.copy(statusBanner = "Renamed conversation.") }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun archiveConversation(conversationId: String, archived: Boolean) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = c.repository.setConversationArchived(conversationId, archived)) {
                is ElvynResult.Ok -> {
                    if (archived && _state.value.activeConversationId == conversationId) {
                        _state.update { it.copy(activeConversationId = null, messages = emptyList(), activeMode = null) }
                    }
                    _state.update { it.copy(statusBanner = if (archived) "Conversation archived." else "Conversation restored.") }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun toggleShowArchivedConversations() {
        _state.update { it.copy(showArchivedConversations = !it.showArchivedConversations) }
        refreshAll()
    }

    fun searchMessages(query: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val results = c.repository.searchMessages(query, _state.value.activeProjectId, limit = 25)
            _state.update { it.copy(searchResults = results) }
        }
    }

    fun forkFromMessage(messageId: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val convId = _state.value.activeConversationId ?: return@launch
            val conv = c.repository.getConversation(convId) ?: return@launch
            c.repository.upsertConversation(conv.copy(activeLeafMessageId = messageId, updatedAtMs = c.clock.nowMs()))
            _state.update {
                it.copy(
                    messages = c.repository.getActiveBranchMessages(convId),
                    statusBanner = "Branched active thread at selected message.",
                )
            }
        }
    }

    fun deleteConversation(conversationId: String, deleteLinkedMemories: Boolean = false) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.repository.deleteConversation(conversationId, deleteLinkedMemories)
            if (_state.value.activeConversationId == conversationId) {
                _state.update { it.copy(activeConversationId = null, messages = emptyList(), activeMode = null) }
            }
            refreshAll()
        }
    }

    fun sendMessage(rawText: String) {
        dispatchMessage(rawText, parentOverrideId = null, captureMemory = true)
    }

    private fun dispatchMessage(rawText: String, parentOverrideId: String?, captureMemory: Boolean) {
        val c = containerRef ?: return
        val repo = c.repository
        val text = rawText.trim()
        val before = _state.value
        if (text.isEmpty() || before.isGenerating || before.loadingMode != null) return

        // A mode answers only with its own model, so ask for the download and keep the draft instead of sending.
        val mode = before.activeMode
        val modeModel = mode?.let(before::modelFor)
        if (modeModel is ModeModel.NeedsDownload) {
            _state.update { it.copy(composerDraft = text, modeDownloadRequest = modeModel.entry) }
            return
        }
        val modelToLoad = (modeModel as? ModeModel.Installed)?.takeUnless { it.isLoaded }?.model
        // Set before anything runs, because loading takes seconds and a second tap must not send twice.
        if (modelToLoad != null) _state.update { it.copy(loadingMode = mode) }

        // Clear persisted draft only once accepted for dispatch.
        updateComposerDraft("")

        viewModelScope.launch(Dispatchers.IO) {
            val now = c.clock.nowMs()
            val projId = _state.value.activeProjectId
            val proj = projId?.let { repo.getProject(it) }
            var activeModel = _state.value.loadedModel

            val convId = _state.value.activeConversationId ?: run {
                val created = Conversation(
                    id = c.idGenerator.newId("conv"),
                    projectId = projId,
                    title = text.take(42),
                    modelId = activeModel?.modelId,
                    generationSettings = _state.value.defaultSettings,
                    createdAtMs = now,
                    updatedAtMs = now,
                )
                repo.upsertConversation(created)
                created.id
            }

            val branch = repo.getActiveBranchMessages(convId)
            val parentId = parentOverrideId ?: branch.lastOrNull()?.id

            val userMsg = ChatMessage(
                id = c.idGenerator.newId("msg"),
                conversationId = convId,
                projectId = projId,
                parentMessageId = parentId,
                role = MessageRole.USER,
                content = text,
                modelId = modelToLoad?.id ?: activeModel?.modelId,
                status = MessageStatus.COMPLETE,
                createdAtMs = now,
            )
            repo.insertMessage(userMsg)
            if (branch.isEmpty()) {
                repo.getConversation(convId)?.let { conv ->
                    repo.upsertConversation(conv.copy(title = text.take(42), updatedAtMs = now))
                }
            }

            // Tier 0 deterministic memory capture with real database receipts.
            val memOutcome = if (captureMemory) {
                c.memoryEngine.processTurnTier0(
                    text = text,
                    sourceType = "CONVERSATION_MESSAGE",
                    sourceId = userMsg.id,
                    activeProjectId = projId,
                    autoCaptureEnabled = _state.value.autoMemoryCapture,
                )
            } else {
                ProcessOutcome(emptyList(), 0, 0, 0)
            }
            val forgetNotice = memOutcome.forgetRequests.firstOrNull()?.let(::describeForget)
            if (memOutcome.receipts.isNotEmpty()) {
                repo.insertMessage(userMsg.copy(memoryReceipts = memOutcome.receipts), updateActiveLeaf = false)
            }

            _state.update {
                it.copy(
                    activeConversationId = convId,
                    messages = repo.getActiveBranchMessages(convId),
                    errorBanner = null,
                    statusBanner = if (forgetNotice != null) {
                        forgetNotice
                    } else if (memOutcome.pendingReviewCount > 0) {
                        "${memOutcome.pendingReviewCount} memory candidate(s) queued for review in Memory."
                    } else if (memOutcome.receipts.isNotEmpty()) {
                        "Saved ${memOutcome.receipts.size} memory receipt(s) locally."
                    } else null,
                )
            }

            if (modelToLoad != null) {
                val settings = repo.getConversation(convId)?.generationSettings ?: _state.value.defaultSettings
                try {
                    loadInstalledModel(
                        c = c,
                        model = modelToLoad,
                        settings = settings,
                        runSmokeTest = !modelToLoad.verificationState.hasLoadedHere(),
                        isRestore = false,
                    )
                } finally {
                    _state.update { it.copy(loadingMode = null) }
                }
                // Read the runtime itself: the user may have unloaded or switched models while this one loaded.
                activeModel = c.inferenceCoordinator.loadedModel.value?.takeIf { it.modelId == modelToLoad.id }
                if (activeModel == null) {
                    _state.update {
                        // An error hides the status banner, so the Forget result has to be said here too.
                        val loadError = it.errorBanner ?: "Your message was saved, but '${modelToLoad.displayName}' is no longer loaded. Tap Regenerate to try again."
                        it.copy(errorBanner = listOfNotNull(forgetNotice, loadError).joinToString(" "))
                    }
                    refreshAll()
                    return@launch
                }
                // Loading the model replaced the Forget result with its own message.
                if (forgetNotice != null) _state.update { it.copy(statusBanner = forgetNotice) }
            }

            if (activeModel == null) {
                _state.update {
                    it.copy(errorBanner = listOfNotNull(forgetNotice, "Your message was saved locally, but no GGUF model is loaded. Import or select a model in Library to generate replies.").joinToString(" "))
                }
                refreshAll()
                return@launch
            }

            // Assemble bounded, project-isolated multi-turn context with untrusted-data fencing.
            val (memHits, _) = c.memoryEngine.retrieveForContext(
                query = text,
                projectId = projId,
                tokenBudget = 550,
            )
            val docCitations = repo.searchDocumentChunksScoped(text, projId, limit = 4)
            val activeSkills = BuiltInSkills.selectRelevant(text)
            val convSettings = repo.getConversation(convId)?.generationSettings ?: _state.value.defaultSettings
            val (pinnedHits, relevantHits) = memHits.partition { it.matchedBy == "PINNED_IDENTITY" }
            // The whole chat goes in; ContextAssembler decides how much of it fits.
            val recentPairs = branch
                .filter { it.status == MessageStatus.COMPLETE || it.status == MessageStatus.INCOMPLETE }
                .map { it.role.name.lowercase() to it.content }

            val assembled = ContextAssembler.assemble(
                userMessage = text,
                projectName = proj?.name,
                projectInstructions = proj?.instructions,
                memoryHits = memHits,
                memoryBlockFenced = relevantHits.joinToString("\n", transform = c.memoryEngine::renderForPrompt),
                docCitations = docCitations,
                activeSkills = activeSkills,
                rollingSummary = repo.getConversation(convId)?.rollingSummary,
                recentMessages = recentPairs,
                contextLimitTokens = activeModel.contextLength,
                reservedOutputTokens = convSettings.maxNewTokens,
                systemOverride = convSettings.systemPromptOverride,
                mood = PersonaMood.FOCUSED,
                modeInstructions = convSettings.workMode?.let(WorkModes::instructions),
                pinnedMemoryBlock = pinnedHits.joinToString("\n", transform = c.memoryEngine::renderForPrompt),
            )

            val turns = assembled.turns.map { PromptTurn(it.first, it.second) }
            val started = c.generationController.startGeneration(
                conversationId = convId,
                projectId = projId,
                parentUserMessageId = userMsg.id,
                modelId = activeModel.modelId,
                turns = turns,
                settings = convSettings,
                citations = assembled.usedCitations,
                memoryReceipts = memOutcome.receipts,
            ) { finishedConvId, errorBanner ->
                _state.update {
                    it.copy(
                        errorBanner = errorBanner,
                        messages = if (it.activeConversationId == finishedConvId) {
                            repo.getActiveBranchMessages(finishedConvId)
                        } else it.messages,
                    )
                }
                refreshAll()
            }
            if (!started) {
                _state.update { it.copy(errorBanner = "A response is already generating.") }
            }
        }
    }

    fun regenerateLast() {
        val branch = _state.value.messages
        val lastUser = branch.lastOrNull { it.role == MessageRole.USER } ?: return
        // The message was read for memories when it was first sent. Reading it again would bring back a deleted one.
        dispatchMessage(lastUser.content, parentOverrideId = lastUser.parentMessageId, captureMemory = false)
    }

    private fun describeForget(outcome: ForgetRequestOutcome): String = when {
        outcome.failed -> "Your Forget request could not be stored. Nothing was deleted."
        outcome.matchCount == 0 -> "No saved memory matches \"${outcome.text.take(60)}\". Nothing was deleted."
        else -> "${outcome.matchCount} saved memory record(s) may match. Open Memory to choose what to forget."
    }

    fun stopGeneration() {
        containerRef?.generationController?.cancelGeneration()
    }

    // --- Memory controls ---

    fun approveMemory(memoryId: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = c.memoryEngine.approvePending(memoryId)) {
                is ElvynResult.Ok -> {
                    _state.update { it.copy(statusBanner = "Memory approved (rev ${res.value.revision}).", mood = PersonaMood.CONTENT) }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun confirmForget(requestId: String, memoryIds: Set<String>) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = c.memoryEngine.confirmForget(requestId, memoryIds)) {
                is ElvynResult.Ok -> _state.update {
                    it.copy(statusBanner = "Deleted ${res.value.size} memory record(s). Your chats keep their text.")
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
            refreshAll()
        }
    }

    fun keepForgetRequestAsMemory(requestId: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = c.memoryEngine.keepForgetRequestAsMemory(requestId)) {
                is ElvynResult.Ok -> _state.update { it.copy(statusBanner = "Kept as a memory (rev ${res.value.revision}).") }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
            refreshAll()
        }
    }

    fun rejectMemory(memoryId: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.memoryEngine.rejectPending(memoryId)
            refreshAll()
        }
    }

    fun editMemory(memoryId: String, content: String, pinned: Boolean) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            when (val res = c.memoryEngine.editMemory(memoryId, content, pinned)) {
                is ElvynResult.Ok -> {
                    _state.update { it.copy(statusBanner = "Updated memory (rev ${res.value.revision}).") }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun addManualMemory(content: String, layer: MemoryLayer, projectScoped: Boolean) {
        val c = containerRef ?: return
        if (content.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            val projId = if (projectScoped) _state.value.activeProjectId else null
            val out = c.memoryEngine.processTurnTier0("Remember ${content.trim()}", "USER_DIRECT", c.idGenerator.newId("manual"), projId)
            _state.update {
                it.copy(
                    statusBanner = "Saved ${out.receipts.size} memory (${out.pendingReviewCount} pending review).",
                    mood = PersonaMood.CONTENT,
                )
            }
            refreshAll()
        }
    }

    fun deleteMemory(memoryId: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.repository.deleteMemoryHard(memoryId)
            _state.update { it.copy(statusBanner = "Memory deleted (logical deletion; see privacy notes on flash wear-leveling).") }
            refreshAll()
        }
    }

    fun loadRevisions(memoryId: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(selectedMemoryRevisions = c.repository.listMemoryRevisions(memoryId)) }
        }
    }

    fun setAutoMemoryCapture(enabled: Boolean) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.repository.setSetting("auto_memory_capture", enabled.toString())
            _state.update { it.copy(autoMemoryCapture = enabled) }
        }
    }

    fun exportEncryptedMemories(uri: Uri, passphrase: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.repository.checkpointWal()
            val jsonPayload = c.memoryEngine.exportJson().toByteArray(Charsets.UTF_8)
            val pass = passphrase.toCharArray()
            val enc = ExportCrypto.encrypt(jsonPayload, pass)
            pass.fill('\u0000')
            when (enc) {
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = enc.error.message) }
                is ElvynResult.Ok -> {
                    try {
                        getApplication<Application>().contentResolver.openOutputStream(uri)?.use { it.write(enc.value) }
                        c.recordAudit("SECURITY", "ENCRYPTED_EXPORT", "INFO", "Exported ${enc.value.size} encrypted bytes.")
                        _state.update { it.copy(statusBanner = "Encrypted memory backup exported (${enc.value.size} bytes).") }
                    } catch (e: Exception) {
                        _state.update { it.copy(errorBanner = "Export failed: ${e.message}") }
                    }
                    refreshAll()
                }
            }
        }
    }

    fun importEncryptedMemories(uri: Uri, passphrase: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val bytes = getApplication<Application>().contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    ?: run {
                        _state.update { it.copy(errorBanner = "Could not open backup file.") }
                        return@launch
                    }
                val pass = passphrase.toCharArray()
                val dec = ExportCrypto.decrypt(bytes, pass)
                pass.fill('\u0000')
                when (dec) {
                    is ElvynResult.Err -> _state.update { it.copy(errorBanner = dec.error.message) }
                    is ElvynResult.Ok -> {
                        val imported = c.memoryEngine.importJson(String(dec.value, Charsets.UTF_8))
                        when (imported) {
                            is ElvynResult.Ok -> _state.update { it.copy(statusBanner = "Imported ${imported.value} memory record(s).") }
                            is ElvynResult.Err -> _state.update { it.copy(errorBanner = imported.error.message) }
                        }
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(errorBanner = "Import failed: ${e.message}") }
            }
            refreshAll()
        }
    }

    // --- Models ---

    fun importGgufFromUri(uri: Uri) {
        val c = containerRef ?: return
        if (transferJob?.isActive == true) return
        transferJob = viewModelScope.launch(Dispatchers.IO) {
            val name = queryDisplayName(uri) ?: "imported.gguf"
            _state.update { it.copy(transferLabel = "Importing $name", errorBanner = null) }
            val res = c.modelStorage.importFromSafUri(uri, name) { p ->
                _state.update { it.copy(transferProgress = p) }
            }
            when (res) {
                is ElvynResult.Ok -> {
                    c.repository.upsertInstalledModel(res.value)
                    c.recordAudit("MODEL", "IMPORT_SAF", "INFO", "Imported ${res.value.displayName} (${res.value.fileSizeBytes} bytes)")
                    _state.update { it.copy(statusBanner = "Imported '${res.value.displayName}'. Run Load & test to activate.") }
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
            _state.update { it.copy(transferProgress = null, transferLabel = null) }
            refreshAll()
        }
    }

    fun downloadCatalogModel(entry: ModelCatalogEntry) {
        val c = containerRef ?: return
        if (transferJob?.isActive == true) return
        val host = URL(entry.downloadUrl).host
        val tokenRes = c.offlinePolicy.issueUserDownloadConsent(
            allowedHost = host,
            purpose = NetworkPurpose.MODEL_DOWNLOAD_USER_INITIATED,
            allowDuringStrictOffline = true,
        )
        if (tokenRes is ElvynResult.Err) {
            _state.update { it.copy(errorBanner = tokenRes.error.message) }
            return
        }
        val token = (tokenRes as ElvynResult.Ok).value
        transferJob = viewModelScope.launch(Dispatchers.IO) {
            c.recordAudit("NETWORK", "USER_DOWNLOAD_START", "SECURITY", "Started consented download of ${entry.filename} from $host")
            _state.update { it.copy(transferLabel = "Downloading ${entry.displayName}", errorBanner = null) }
            try {
                val res = c.modelStorage.downloadCatalogModel(entry, token) { p ->
                    _state.update { it.copy(transferProgress = p) }
                }
                when (res) {
                    is ElvynResult.Ok -> {
                        c.repository.upsertInstalledModel(res.value)
                        _state.update { it.copy(statusBanner = "Downloaded '${entry.displayName}' (SHA-256 verified). Tap Load to run.") }
                    }
                    is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
                }
            } finally {
                token.revoke()
                _state.update { it.copy(transferProgress = null, transferLabel = null) }
                refreshAll()
            }
        }
    }

    fun downloadCustomModelUrl(rawUrl: String, displayName: String, expectedSha256: String) {
        val c = containerRef ?: return
        if (transferJob?.isActive == true) return
        val normalized = c.modelStorage.normalizeModelDownloadUrl(rawUrl)
        val parsed = try {
            URL(normalized)
        } catch (e: Exception) {
            _state.update { it.copy(errorBanner = "Invalid model URL: ${e.message}") }
            return
        }
        if (!parsed.protocol.equals("https", ignoreCase = true)) {
            _state.update { it.copy(errorBanner = "Only HTTPS URLs are permitted.") }
            return
        }
        val tokenRes = c.offlinePolicy.issueUserDownloadConsent(
            allowedHost = parsed.host,
            purpose = NetworkPurpose.MODEL_DOWNLOAD_USER_INITIATED,
            allowDuringStrictOffline = true,
        )
        if (tokenRes is ElvynResult.Err) {
            _state.update { it.copy(errorBanner = tokenRes.error.message) }
            return
        }
        val token = (tokenRes as ElvynResult.Ok).value
        transferJob = viewModelScope.launch(Dispatchers.IO) {
            c.recordAudit("NETWORK", "CUSTOM_DOWNLOAD_START", "SECURITY", "Started consented custom download from ${parsed.host}")
            _state.update { it.copy(transferLabel = "Downloading custom GGUF", errorBanner = null) }
            try {
                val res = c.modelStorage.downloadCustomUrlModel(
                    rawUrl = normalized,
                    displayName = displayName.ifBlank { null },
                    expectedSha256 = expectedSha256.ifBlank { null },
                    consentToken = token,
                ) { p ->
                    _state.update { it.copy(transferProgress = p) }
                }
                when (res) {
                    is ElvynResult.Ok -> {
                        c.repository.upsertInstalledModel(res.value)
                        _state.update { it.copy(statusBanner = "Downloaded '${res.value.displayName}'. Run Load & test to activate.") }
                    }
                    is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
                }
            } finally {
                token.revoke()
                _state.update { it.copy(transferProgress = null, transferLabel = null) }
                refreshAll()
            }
        }
    }

    fun cancelTransfer() {
        transferJob?.cancel()
        _state.update { it.copy(transferProgress = null, transferLabel = null, statusBanner = "Transfer cancelled (partial downloads kept for resume).") }
    }

    fun loadModel(
        model: InstalledModel,
        settingsOverride: GenerationSettings? = null,
        runSmokeTest: Boolean = true,
        isRestore: Boolean = false,
    ) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val s = settingsOverride ?: _state.value.defaultSettings
            if (settingsOverride != null) {
                saveDefaultSettingsSync(c, settingsOverride)
            }
            loadInstalledModel(c, model, s, runSmokeTest, isRestore)
        }
    }

    /** Loads [model] with [settings] without changing the saved defaults, and returns when it is ready or has failed. */
    private suspend fun loadInstalledModel(
        c: ElvynContainer,
        model: InstalledModel,
        settings: GenerationSettings,
        runSmokeTest: Boolean,
        isRestore: Boolean,
    ) {
        val loadConfig = EngineLoadConfig.fromSettings(settings)
        val res = c.inferenceCoordinator.loadOrSwitchModel(
            modelId = model.id,
            filePath = model.filePath,
            contextLength = loadConfig.contextLength,
            threads = loadConfig.threads,
            runSmokeTest = runSmokeTest,
            configOverride = loadConfig,
            displayName = model.displayName,
            isRestore = isRestore,
        )
        when (res) {
            is ElvynResult.Ok -> {
                val hasTrustedHash = !model.sha256.isNullOrBlank() &&
                    model.sha256.equals(model.expectedSha256, ignoreCase = true)
                val newState = if (hasTrustedHash) ModelVerificationState.VERIFIED_HASH_AND_LOAD else ModelVerificationState.VERIFIED_LOAD_ONLY
                c.repository.upsertInstalledModel(
                    model.copy(
                        verificationState = newState,
                        verificationNote = "Loaded via ${res.value.backendDescription} in ${res.value.loadTimeMs} ms (ctx=${res.value.contextLength}, kv=${res.value.kvCacheType}, RSS=${res.value.rssMbAfterLoad} MiB).",
                        isActive = true,
                        lastUsedAtMs = c.clock.nowMs(),
                    ),
                )
                c.repository.setActiveModel(model.id)
                _state.update {
                    it.copy(statusBanner = "Loaded '${model.displayName}' in ${res.value.loadTimeMs} ms (${res.value.performanceProfile.label}, KV ${res.value.kvCacheType}).")
                }
            }
            is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
        }
        refreshAll()
    }

    /** Only a real load on this device sets these two states, so a model in one of them can skip the smoke test. */
    private fun ModelVerificationState.hasLoadedHere(): Boolean =
        this == ModelVerificationState.VERIFIED_HASH_AND_LOAD || this == ModelVerificationState.VERIFIED_LOAD_ONLY

    fun restoreEvictedModel() {
        val evicted = _state.value.evictedRecord ?: return
        val match = _state.value.installedModels.find { it.id == evicted.modelId }
        if (match == null) {
            dismissEvictionNotice()
            _state.update { it.copy(errorBanner = "Previously loaded model is no longer installed.") }
            return
        }
        val restoreSettings = _state.value.defaultSettings.copy(
            contextLength = evicted.contextLength,
            threads = evicted.threads,
            performanceProfile = evicted.performanceProfile,
        )
        loadModel(match, settingsOverride = restoreSettings, runSmokeTest = false, isRestore = true)
    }

    fun unloadModel() {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val clean = c.inferenceCoordinator.unloadModel("Explicit user unload.")
            c.repository.setActiveModel(null)
            _state.update {
                if (clean) it.copy(statusBanner = "Model unloaded and native memory released. Memories and chats remain intact.")
                else it.copy(errorBanner = "Native runtime did not confirm full model release.")
            }
            refreshAll()
        }
    }

    /**
     * Explicit user action: stop generation, checkpoint DB WAL, unload native model cleanly,
     * verify release, and finish the Android activity normally (never System.exit / killProcess).
     */
    fun unloadModelAndExit(onExitReady: () -> Unit) {
        val c = containerRef
        if (c == null) {
            onExitReady()
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            c.generationController.cancelAndAwait()
            // Wait for generation cancel + final DB write + native model release before checkpointing WAL.
            c.inferenceCoordinator.unloadModel("Unload Model & Exit.")
            c.repository.setActiveModel(null)
            c.repository.checkpointWal()
            viewModelScope.launch(Dispatchers.Main) {
                onExitReady()
            }
        }
    }

    fun removeModel(model: InstalledModel) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            if (_state.value.loadedModel?.modelId == model.id) {
                c.inferenceCoordinator.unloadModel("Removed active model.")
            }
            c.modelStorage.deleteModelFile(model.filePath)
            c.repository.deleteInstalledModel(model.id)
            _state.update { it.copy(statusBanner = "Removed '${model.displayName}'. All conversations and memories are retained.") }
            refreshAll()
        }
    }

    // --- Factory Reset ---

    fun factoryResetAllData() {
        val c = containerRef ?: return
        if (_state.value.isResetting) return
        _state.update { it.copy(isResetting = true, lastResetReport = null, errorBanner = null) }
        viewModelScope.launch(Dispatchers.IO) {
            val report = c.factoryResetManager.executeReset(
                inferenceCoordinator = c.inferenceCoordinator,
                repository = c.repository,
                modelStorage = c.modelStorage,
                cancelTransfers = { transferJob?.cancel() },
                cancelGeneration = { c.generationController.cancelAndAwait() },
                stopOwnedServices = { /* No persistent background keepalive service is owned. */ },
            )
            _state.update {
                it.copy(
                    isResetting = false,
                    lastResetReport = report,
                    statusBanner = if (report.allClean) "All ELVYN-owned data wiped cleanly." else "Factory reset completed with warnings; review report.",
                    errorBanner = if (report.allClean) null else "Some ELVYN-owned items could not be deleted.",
                )
            }
            if (report.allClean) {
                detachContainerObservers()
                containerRef = null
                app.reinitializeAfterFactoryReset()
            }
        }
    }

    fun dismissResetReport() {
        _state.update { it.copy(lastResetReport = null) }
    }

    // --- Documents ---

    fun importDocumentFromUri(uri: Uri) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val cr = getApplication<Application>().contentResolver
            val name = queryDisplayName(uri) ?: "document.txt"
            val mime = cr.getType(uri) ?: "application/octet-stream"
            val bytes = try {
                cr.openInputStream(uri)?.use { it.readBytes() }
            } catch (e: Exception) {
                _state.update { it.copy(errorBanner = "Unable to read file: ${e.message}") }
                return@launch
            } ?: return@launch

            val parsed = c.documentParser.parseBytes(bytes, name, mime, _state.value.activeProjectId)
            c.repository.insertDocumentWithChunks(parsed.record, parsed.chunks)
            val msg = if (parsed.record.parseStatus.name in setOf("OK", "PARTIAL")) {
                "Indexed '$name': ${parsed.record.parseMessage}"
            } else {
                "Import warning for '$name' (${parsed.record.parseStatus}): ${parsed.record.parseMessage}"
            }
            _state.update {
                if (parsed.record.parseStatus.name in setOf("OK", "PARTIAL")) it.copy(statusBanner = msg)
                else it.copy(errorBanner = msg)
            }
            refreshAll()
        }
    }

    fun deleteDocument(docId: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.repository.deleteDocument(docId)
            refreshAll()
        }
    }

    // --- Agent tools & approvals ---

    fun runToolQuick(toolName: String, argsJson: String) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val req = ToolCallRequest(
                callId = c.idGenerator.newId("call"),
                taskId = null,
                idempotencyKey = c.idGenerator.newId("idem"),
                toolName = toolName,
                argumentsJson = argsJson,
                projectId = _state.value.activeProjectId,
                origin = "USER_EXPLICIT",
            )
            when (val res = c.toolExecutor.invoke(req)) {
                is ElvynResult.Ok -> _state.update { it.copy(statusBanner = "Receipt: ${res.value.resultJson.take(180)}") }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
            refreshAll()
        }
    }

    fun decideApproval(request: ApprovalRequest, approve: Boolean) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val updated = request.copy(
                status = if (approve) ApprovalStatus.APPROVED else ApprovalStatus.REJECTED,
                decidedAtMs = c.clock.nowMs(),
            )
            c.repository.upsertApproval(updated)
            if (approve) {
                val res = c.toolExecutor.invoke(
                    ToolCallRequest(
                        callId = c.idGenerator.newId("call"),
                        taskId = request.taskId,
                        idempotencyKey = request.idempotencyKey,
                        toolName = request.toolName,
                        argumentsJson = request.argumentsJson,
                        projectId = _state.value.activeProjectId,
                        origin = "USER_EXPLICIT",
                    ),
                    explicitApprovalId = request.id,
                )
                when (res) {
                    is ElvynResult.Ok -> _state.update { it.copy(statusBanner = "Approved & executed: ${res.value.summary}") }
                    is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
                }
            } else {
                _state.update { it.copy(statusBanner = "Rejected '${request.toolName}'.") }
            }
            refreshAll()
        }
    }

    fun runWorkspaceBriefTask() {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val now = c.clock.nowMs()
            val taskId = c.idGenerator.newId("task")
            val projId = _state.value.activeProjectId
            val task = AgentTask(
                id = taskId,
                projectId = projId,
                conversationId = _state.value.activeConversationId,
                goal = "Offline workspace context & memory check",
                state = AgentTaskState.PLANNING,
                currentStepIndex = 0,
                createdAtMs = now,
                updatedAtMs = now,
            )
            c.repository.upsertAgentTask(task)
            val planned = listOf(
                PlannedAgentStep(
                    step = AgentStep(c.idGenerator.newId("step"), taskId, 0, "Inspect active project context", "get_project_context", c.idGenerator.newId("k"), "PENDING", updatedAtMs = now),
                    argumentsJson = "{}",
                    origin = "USER_EXPLICIT",
                ),
                PlannedAgentStep(
                    step = AgentStep(c.idGenerator.newId("step"), taskId, 1, "Search relevant saved memories", "search_memory", c.idGenerator.newId("k"), "PENDING", updatedAtMs = now),
                    argumentsJson = """{"query":"kotlin"}""",
                    origin = "USER_EXPLICIT",
                ),
                PlannedAgentStep(
                    step = AgentStep(c.idGenerator.newId("step"), taskId, 2, "Check indexed documents", "search_documents", c.idGenerator.newId("k"), "PENDING", updatedAtMs = now),
                    argumentsJson = """{"query":"note"}""",
                    origin = "USER_EXPLICIT",
                ),
                PlannedAgentStep(
                    step = AgentStep(c.idGenerator.newId("step"), taskId, 3, "Record local timestamp", "date_time", c.idGenerator.newId("k"), "PENDING", updatedAtMs = now),
                    argumentsJson = "{}",
                    origin = "USER_EXPLICIT",
                ),
            )
            for (p in planned) {
                c.repository.upsertAgentStep(p.step, p.argumentsJson)
            }
            val finalTask = c.agentTaskRunner.runOrResume(taskId, planned)
            _state.update {
                if (finalTask.state == AgentTaskState.COMPLETED) {
                    it.copy(statusBanner = "Completed offline workspace task (${finalTask.currentStepIndex}/4 steps).")
                } else {
                    it.copy(errorBanner = finalTask.errorMessage ?: "Task ended in state ${finalTask.state}")
                }
            }
            refreshAll()
        }
    }

    // --- Settings ---

    fun setStrictOfflineMode(enabled: Boolean) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            c.setStrictOfflineMode(enabled)
            refreshAll()
        }
    }

    fun applyPerformanceProfile(profile: PerformanceProfile) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val current = _state.value.defaultSettings
            val updated = current.copy(
                performanceProfile = profile,
                threads = profile.defaultThreadsCap,
                contextLength = current.contextLength.coerceAtMost(profile.maxAutoContext).coerceAtLeast(512),
            )
            saveDefaultSettingsSync(c, updated)
            _state.update {
                it.copy(statusBanner = "Profile set to ${profile.label}. Reload active model to apply engine parameters.")
            }
        }
    }

    fun updateDefaultSettings(settings: GenerationSettings) {
        val c = containerRef ?: return
        viewModelScope.launch(Dispatchers.IO) {
            saveDefaultSettingsSync(c, settings)
            _state.update { it.copy(statusBanner = "Saved default generation settings.") }
        }
    }

    private fun saveDefaultSettingsSync(c: ElvynContainer, settings: GenerationSettings) {
        c.repository.setSetting("default_gen_settings", settingsJson.encodeToString(settings))
        _state.update { it.copy(defaultSettings = settings) }
    }

    private fun queryDisplayName(uri: Uri): String? =
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
}
