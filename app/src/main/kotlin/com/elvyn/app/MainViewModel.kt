package com.elvyn.app

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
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
import com.elvyn.core.common.MessageAttachment
import com.elvyn.core.common.MessageHit
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.ModelCatalogEntry
import com.elvyn.core.common.ModelFit
import com.elvyn.core.common.ModelResidencyRecord
import com.elvyn.core.common.ModelVerificationState
import com.elvyn.core.common.NetworkAuditEntry
import com.elvyn.core.common.NightQuestion
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.common.PersonaMood
import com.elvyn.core.common.PhoneMemory
import com.elvyn.core.common.Project
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.RuntimeMemorySnapshot
import com.elvyn.core.common.SkillManifest
import com.elvyn.core.common.ToolCallRequest
import com.elvyn.core.common.ToolDefinition
import com.elvyn.core.common.WorkMode
import com.elvyn.core.common.sizeText
import com.elvyn.core.documents.LocalDocumentParser
import com.elvyn.core.inference.EngineLoadConfig
import com.elvyn.core.inference.InferenceState
import com.elvyn.core.inference.LifecycleTransitionEvent
import com.elvyn.core.inference.LoadedModelRuntimeInfo
import com.elvyn.core.inference.PictureEngine
import com.elvyn.core.inference.SpeedReport
import com.elvyn.core.memory.ForgetMatch
import com.elvyn.core.memory.ForgetMatcher
import com.elvyn.core.memory.ForgetRequestOutcome
import com.elvyn.core.memory.ProcessOutcome
import com.elvyn.core.memory.isForgetRequest
import com.elvyn.core.models.ModeModel
import com.elvyn.core.models.ModelCatalog
import com.elvyn.core.models.WorkModes
import com.elvyn.core.security.ExportCrypto
import java.io.IOException
import java.net.URL
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

data class ElvynUiState(
    val isInitializing: Boolean = true,
    val initError: String? = null,
    val projects: List<Project> = emptyList(),
    val activeProjectId: String? = null,
    val conversations: List<Conversation> = emptyList(),
    val showArchivedConversations: Boolean = false,
    val activeConversationId: String? = null,
    val composerDraft: String = "",
    val draftPhotos: List<DraftPhoto> = emptyList(),
    /** The files on this phone with which models see photos, by id. */
    val photoReaders: Set<String> = emptySet(),
    /** Whether search also finds what is meant and not only what is written. */
    val findsMeaning: Boolean = false,
    /** Messages that say something like the searched words without holding them. */
    val similarResults: List<MessageHit> = emptyList(),
    /** Whether the files that make pictures are here. */
    val makesPictures: Boolean = false,
    /** Whether the next message describes a picture. */
    val pictureMode: Boolean = false,
    /** Set when a picture was wanted and the files for that are not here. */
    val offersPictures: Boolean = false,
    /** How far the picture is that is being made. */
    val picture: PictureProgress? = null,
    /** What the phone can do about the last message. It waits for a tap. */
    val offered: OfferedAction? = null,
    /** Messages that are answered while the phone charges. */
    val nightQuestions: Set<String> = emptySet(),
    /** Set when a photo was wanted and the model needs one more file to see it. */
    val photoReaderRequest: Sight.NeedsReader? = null,
    val messages: List<ChatMessage> = emptyList(),
    val searchResults: List<MessageHit> = emptyList(),
    /** Projects without chats are not in here. */
    val projectChatCounts: Map<String, Int> = emptyMap(),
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
    /** Set while a message that is too long to read at once is read in parts, before its reply starts. */
    val reading: ReadingProgress? = null,
    val streamingConversationId: String? = null,
    val streamingPlaceholderMessageId: String? = null,
    val onboardingCompleted: Boolean? = null,
    /** True while Settings shows the introduction again. Back then returns to the app instead of leaving it. */
    val onboardingIsReplay: Boolean = false,
    val strictOfflineMode: Boolean = true,
    val autoMemoryCapture: Boolean = true,
    /** Whether ELVYN asks for the fingerprint or screen lock, and whether it waits for it now. */
    val appLock: Boolean = false,
    val locked: Boolean = false,
    /** Grows when another app handed something over, which belongs into the chat. */
    val chatRequests: Int = 0,
    /** Whether every reply is read out while it is written. */
    val readReplies: Boolean = false,
    /** Whether Coco's own voice is on this phone, and which voice is chosen: one of [NaturalVoice.VOICES] or that of the phone. */
    val hasNaturalVoice: Boolean = false,
    val voice: String = NaturalVoice.DEFAULT,
    /** The message that a voice reads out now. */
    val spokenMessageId: String? = null,
    /** What the microphone heard so far, or null while it is off. */
    val hearing: Hearing? = null,
    val voiceInputAvailable: Boolean = false,
    val defaultSettings: GenerationSettings = GenerationSettings(),
    /** The model that is being downloaded or imported, if any. */
    val transfer: ModelTransfer? = null,
    val availableStorageBytes: Long = 0L,
    val storageUsageByDir: Map<String, Long> = emptyMap(),
    val memorySnapshot: RuntimeMemorySnapshot = RuntimeMemorySnapshot(),
    val hardwareTopology: HardwareTopologySnapshot? = null,
    val currentRssMb: Long = 0L,
    val peakRssMb: Long = 0L,
    val nativeAvailable: Boolean = false,
    val nativeSystemInfo: String = "",
    val isCheckingSpeed: Boolean = false,
    /** The last speed check, as text to copy. */
    val speedReport: String? = null,
    val dbIntegrity: String = "pending",
    val lastResetReport: FactoryResetReport? = null,
    val isResetting: Boolean = false,
    /** What just happened to Coco, such as a saved memory. IDLE when nothing did. [cocoMood] says what is shown. */
    val mood: PersonaMood = PersonaMood.IDLE,
    /** The file that is being read into the documents, or null. */
    val readingDocument: String? = null,
    val statusBanner: String? = null,
    val errorBanner: String? = null,
    /** Mode of the open chat, or null for a chat that uses whichever model is loaded. */
    val activeMode: WorkMode? = null,
    /** The user's own model per mode, by installed model id. A missing entry means the mode's default model. */
    val chosenModeModels: Map<WorkMode, String> = emptyMap(),
    /** Null until it is known. Nothing is called too big before that. */
    val phoneMemory: PhoneMemory? = null,
    /** The mode whose model is being loaded for a message that was just sent. */
    val loadingMode: WorkMode? = null,
    /** Set when a message could not be sent because its mode's model is not on this device. */
    val modeDownloadRequest: ModelCatalogEntry? = null,
) {
    fun modelFor(mode: WorkMode): ModeModel =
        WorkModes.resolve(mode, chosenModeModels[mode], installedModels, loadedModel?.modelId, phoneMemory)

    val sight: Sight
        get() = Sight.of(Sight.answering(activeMode?.let(::modelFor), installedModels.find { it.id == loadedModel?.modelId }), photoReaders)

    /** Whether this phone can load a model with this much in memory, or null while that is not known. */
    /** Whether a message is being prepared or answered, so that no other can be sent. */
    val isBusy: Boolean get() = isGenerating || loadingMode != null || reading != null

    fun fitOf(weights: Long, contextLength: Int): ModelFit? = phoneMemory?.let { ModelFit.onThisPhone(weights, contextLength, it) }
}

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as ElvynApplication
    private val settingsJson = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    private val _state = MutableStateFlow(ElvynUiState())
    val state: StateFlow<ElvynUiState> = _state.asStateFlow()

    @Volatile
    private var containerRef: ElvynContainer? = null
    private var containerObserverJobs = mutableListOf<Job>()

    /** Newest draft waiting to be stored. Conflated, so an older one can never be written after it (AUD-027). */
    private val draftWrites = Channel<String>(Channel.CONFLATED)
    private val refreshRequests = Channel<Unit>(Channel.CONFLATED)

    /** An unexpected failure, such as a full disk, becomes a message. Without this it would close the app. */
    private val reportFailure = CoroutineExceptionHandler { _, e ->
        if (e !is Exception) throw e
        _state.update { it.copy(errorBanner = say(R.string.that_did_not_finish, e.message ?: e.javaClass.simpleName)) }
    }

    private val lock = AppLock(SystemClock::elapsedRealtime)
    private val readAloud = ReadAloud(
        application,
        natural = {
            val chosen = _state.value.voice
            containerRef?.naturalVoice?.takeIf { chosen != NaturalVoice.OF_THE_PHONE }?.let { ReadAloud.Natural(it, chosen) }
        },
        onProblem = ::showProblem,
    )
    private val voiceInput = VoiceInput(
        application,
        onText = { heard -> updateComposerDraft(listOf(_state.value.composerDraft.trim(), heard).filter { it.isNotEmpty() }.joinToString(" ")) },
        onProblem = ::showProblem,
    )

    fun showProblem(text: String) = _state.update { it.copy(errorBanner = text) }

    private fun launchIo(block: suspend CoroutineScope.() -> Unit): Job =
        viewModelScope.launch(Dispatchers.IO + reportFailure, block = block)

    init {
        viewModelScope.launch { readAloud.speaking.collect { id -> _state.update { it.copy(spokenMessageId = id) } } }
        viewModelScope.launch { voiceInput.hearing.collect { heard -> _state.update { it.copy(hearing = heard) } } }
        viewModelScope.launch(Dispatchers.Default) {
            val available = VoiceInput.isAvailable(application)
            _state.update { it.copy(voiceInputAvailable = available) }
        }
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

    private fun detachContainerObservers(): List<Job> {
        val jobs = containerObserverJobs.toList()
        jobs.forEach { it.cancel() }
        containerObserverJobs.clear()
        return jobs
    }

    private fun attachContainer(c: ElvynContainer) {
        if (containerRef === c) return
        detachContainerObservers()
        containerRef = c
        _state.update { it.copy(phoneMemory = c.phoneMemory()) }

        containerObserverJobs += viewModelScope.launch {
            c.inferenceCoordinator.state.collect { infState ->
                _state.update { it.copy(inferenceState = infState, mood = PersonaMood.IDLE) }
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
            c.transfers.state.collect { t -> _state.update { it.copy(transfer = t) } }
        }
        containerObserverJobs += viewModelScope.launch {
            c.transfers.outcome.filterNotNull().collect { result ->
                _state.update { if (result.isError) it.copy(errorBanner = result.message) else it.copy(statusBanner = result.message, mood = if (result.arrived) PersonaMood.HAPPY else PersonaMood.IDLE) }
                c.transfers.outcomeShown(result)
                refreshAll()
            }
        }
        containerObserverJobs += viewModelScope.launch {
            c.inferenceCoordinator.lifecycleHistory.collect { hist ->
                _state.update { it.copy(lifecycleHistory = hist) }
            }
        }
        containerObserverJobs += viewModelScope.launch {
            var watched = false
            c.generationController.state.collect { gen ->
                val finished = watched && !gen.isGenerating
                watched = true
                // Read the stored reply before the live one disappears, so the chat never shows the empty placeholder.
                val shown = _state.value.activeConversationId
                val stored = if (finished && shown != null) readBranch(c, shown) else null
                _state.update {
                    it.copy(
                        isGenerating = gen.isGenerating,
                        streamingConversationId = gen.conversationId,
                        streamingPlaceholderMessageId = gen.placeholderMessageId,
                        picture = gen.picture,
                        messages = if (stored != null && it.activeConversationId == shown) stored else it.messages,
                        errorBanner = if (finished) gen.errorMessage else it.errorBanner,
                    )
                }
                if (finished) refreshAll()
            }
        }
        containerObserverJobs += viewModelScope.launch(Dispatchers.Default) {
            c.generationController.state.map { gen -> gen.placeholderMessageId.takeIf { gen.isGenerating } }.distinctUntilChanged()
                .collect { id -> if (id != null && _state.value.readReplies) readWhileWritten(c, id) }
        }
        containerObserverJobs += launchIo {
            for (request in refreshRequests) {
                try {
                    refreshNow(c)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _state.update { it.copy(errorBanner = say(R.string.could_not_read_the_saved_data, e.message.orEmpty())) }
                }
            }
        }
        containerObserverJobs += launchIo {
            for (draft in draftWrites) {
                try { c.repository.setSetting("composer_draft", draft) } catch (_: Exception) {}
            }
        }

        // Load lightweight persisted settings first so Onboarding vs Chat appears immediately.
        launchIo {
            val repo = c.repository
            val rawSettings = repo.getSetting("default_gen_settings", "")
            val restoredSettings = if (rawSettings.isNotBlank()) {
                try { settingsJson.decodeFromString<GenerationSettings>(rawSettings) } catch (_: Exception) { GenerationSettings() }
            } else {
                GenerationSettings()
            }
            val completedOnboarding = repo.getSetting("onboarding_completed", "false").toBooleanStrictOrNull() ?: false
            val savedDraft = repo.getSetting("composer_draft", "")
            val appLock = repo.getSetting(KEY_APP_LOCK, "false").toBoolean()
            // Before the first message can be sent, so no prompt uses an entry saved by mistake (AUD-002).
            val reopened = c.memoryEngine.reopenWronglySavedForgetRequests()
            _state.update {
                it.copy(
                    statusBanner = if (reopened > 0) {
                        sayMany(R.plurals.forget_reopened, reopened)
                    } else it.statusBanner,
                    isInitializing = false,
                    initError = null,
                    defaultSettings = restoredSettings,
                    onboardingCompleted = completedOnboarding,
                    composerDraft = savedDraft,
                    appLock = appLock,
                    locked = appLock && lock.isDue(),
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

    private suspend fun readBranch(c: ElvynContainer, conversationId: String): List<ChatMessage>? = withContext(Dispatchers.IO) {
        try { c.repository.getActiveBranchMessages(conversationId) } catch (_: Exception) { null }
    }

    /** Asks for one more look at the stored data. Requests made while one is waiting are answered together. */
    fun refreshAll() {
        refreshRequests.trySend(Unit)
    }

    private fun refreshNow(c: ElvynContainer) {
        val repo = c.repository
        val s = _state.value
        val activeProj = s.activeProjectId
        val projects = repo.listProjects()
        val chatCounts = repo.countChatsByProject()
        val conversations = repo.listConversations(
            projectId = activeProj,
            filterByProject = activeProj != null,
            includeArchived = s.showArchivedConversations,
        )
        val convId = s.activeConversationId?.takeIf { id ->
            // Search also opens archived chats, which the list leaves out.
            conversations.any { it.id == id } || repo.getConversation(id)?.let { activeProj == null || it.projectId == activeProj } == true
        }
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
        val skills = repo.listSkillManifests()
        val approvals = repo.listApprovals()
        val receipts = repo.listActionReceipts()
        val tasks = repo.listAgentTasks()
        val audit = repo.listAuditEvents()
        val storage = c.modelStorage.availableStorageBytes()

        val night = repo.listNightQuestions().map { it.messageId }.toSet()

        var outdated = false
        _state.update {
            // The user may have opened another chat or project while this was read. Never switch them back.
            outdated = it.activeProjectId != s.activeProjectId || it.activeConversationId != s.activeConversationId ||
                it.showArchivedConversations != s.showArchivedConversations
            if (outdated) return@update it
            it.copy(
                chosenModeModels = chosenModeModels,
                activeMode = activeMode,
                projects = projects,
                projectChatCounts = chatCounts,
                conversations = conversations,
                activeConversationId = convId,
                messages = if (it.messages === s.messages) messages else it.messages,
                memories = memories,
                forgetMatches = forgetMatches,
                projectDecisions = decisions,
                documents = docs,
                installedModels = models,
                photoReaders = c.installedPhotoReaders(),
                findsMeaning = c.meanings.isReady,
                makesPictures = c.modelStorage.pictureFiles.isReady,
                hasNaturalVoice = c.naturalVoice.isReady,
                voice = repo.getSetting(KEY_VOICE, NaturalVoice.DEFAULT),
                nightQuestions = night,
                skills = skills,
                tools = c.toolExecutor.listDefinitions(),
                approvals = approvals,
                actionReceipts = receipts,
                agentTasks = tasks,
                auditEvents = audit,
                networkAuditEvents = c.offlinePolicy.recentAuditEvents(),
                strictOfflineMode = c.offlinePolicy.strictOfflineMode,
                autoMemoryCapture = autoCap,
                readReplies = repo.getSetting(KEY_READ_REPLIES, "false").toBoolean(),
                availableStorageBytes = storage,
                memorySnapshot = memSnap,
                currentRssMb = memSnap.vmRssMb,
                peakRssMb = memSnap.vmHwmMb,
                nativeAvailable = c.inferenceCoordinator.isNativeAvailable,
            )
        }
        if (outdated) refreshAll()
    }

    /**
     * Populates Diagnostics-only measurements (CPU topology, native flags, storage directory sizes)
     * lazily when Settings/Diagnostics opens so cold start stays fast.
     */
    fun refreshDiagnostics() {
        val c = containerRef ?: return
        launchIo {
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

    /** Measures the loaded model on each choice of processor cores, for the user to read or send on. */
    fun checkSpeed() {
        val c = containerRef ?: return
        val model = _state.value.loadedModel ?: return
        if (_state.value.isCheckingSpeed || _state.value.isGenerating) return
        _state.update { it.copy(isCheckingSpeed = true, speedReport = null) }
        launchIo {
            try {
                val heatBefore = app.phoneHeat
                val speeds = c.inferenceCoordinator.measureSpeed()
                val topology = c.inferenceCoordinator.hardwareTopology()
                val report = SpeedReport.text(
                    modelName = _state.value.installedModels.find { it.id == model.modelId }?.displayName ?: model.modelId,
                    engine = "${model.backendDescription}, context ${model.contextLength}, KV ${model.kvCacheType}, ${model.performanceProfile.label}",
                    cores = topology?.let { "${it.totalCores}, ${it.perfCores} of them fast, ${it.maxFreqKhz / 1000} MHz" } ?: "unknown",
                    speeds = speeds,
                    heatBefore = heatBefore,
                    heatAfter = app.phoneHeat,
                    version = BuildConfig.VERSION_NAME,
                )
                _state.update { it.copy(speedReport = report.takeIf { speeds.isNotEmpty() }) }
            } finally {
                _state.update { it.copy(isCheckingSpeed = false) }
            }
        }
    }

    fun completeOnboarding() {
        val c = containerRef ?: return
        launchIo {
            c.repository.setSetting("onboarding_completed", "true")
            _state.update { it.copy(onboardingCompleted = true, onboardingIsReplay = false) }
        }
    }

    fun openOnboarding() {
        _state.update { it.copy(onboardingCompleted = false, onboardingIsReplay = true) }
    }

    fun runIntegrityCheck() {
        val c = containerRef ?: return
        launchIo {
            val res = c.repository.integrityCheck().getOrNull() ?: "error"
            _state.update { it.copy(dbIntegrity = res, statusBanner = say(R.string.check_of_the_encrypted_storage, res)) }
            refreshDiagnostics()
        }
    }

    fun clearBanners() {
        _state.update { it.copy(statusBanner = null, errorBanner = null, mood = PersonaMood.IDLE) }
    }

    fun dismissEvictionNotice() {
        containerRef?.inferenceCoordinator?.dismissEvictionNotice()
    }

    fun updateComposerDraft(text: String) {
        _state.update { it.copy(composerDraft = text) }
        if (text.length <= MAX_STORED_DRAFT_CHARS) draftWrites.trySend(text)
    }

    // --- Projects ---

    fun selectProject(projectId: String?) {
        _state.update { it.copy(activeProjectId = projectId, activeConversationId = null, activeMode = null) }
        refreshAll()
    }

    fun createProject(name: String, description: String, instructions: String) {
        val c = containerRef ?: return
        if (name.isBlank()) {
            _state.update { it.copy(errorBanner = say(R.string.project_name_cannot_be_empty)) }
            return
        }
        launchIo {
            val now = c.clock.nowMs()
            val proj = Project(c.idGenerator.newId("proj"), name.trim(), description.trim(), instructions.trim(), now, now)
            when (val res = c.repository.createProject(proj)) {
                is ElvynResult.Ok -> {
                    _state.update {
                        // The chat on screen belongs to another place, so the next message must not go there.
                        it.copy(
                            activeProjectId = proj.id,
                            activeConversationId = null,
                            activeMode = null,
                            statusBanner = say(R.string.the_project_is_ready, proj.name),
                        )
                    }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun updateProjectInstructions(projectId: String, instructions: String) {
        val c = containerRef ?: return
        launchIo {
            when (val res = c.repository.updateProjectInstructions(projectId, instructions)) {
                is ElvynResult.Ok -> {
                    _state.update { it.copy(statusBanner = say(R.string.the_instructions_are_saved)) }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    /** [deleteChats] is the owner's answer for this project. Chats that are kept stay, outside any project (AUD-018). */
    fun deleteProject(projectId: String, deleteChats: Boolean) {
        val c = containerRef ?: return
        launchIo {
            // A reply still being written for this project could not be stored any more.
            val replying = _state.value.streamingConversationId?.let { c.repository.getConversation(it) }
            if (replying?.projectId == projectId) c.generationController.cancelAndAwait()
            val name = c.repository.getProject(projectId)?.name ?: return@launchIo
            val chats = c.repository.countChatsByProject()[projectId] ?: 0
            val openChat = _state.value.activeConversationId?.let { c.repository.getConversation(it) }
            if (!done(c.repository.deleteProject(projectId, deleteChats))) return@launchIo
            c.dropSavedChats()
            _state.update {
                val openChatGone = deleteChats && openChat?.projectId == projectId && it.activeConversationId == openChat.id
                it.copy(
                    activeProjectId = it.activeProjectId.takeUnless { id -> id == projectId },
                    activeConversationId = if (openChatGone) null else it.activeConversationId,
                    messages = if (openChatGone) emptyList() else it.messages,
                    activeMode = if (openChatGone) null else it.activeMode,
                    statusBanner = when {
                        chats == 0 -> say(R.string.removed, name)
                        deleteChats -> sayMany(R.plurals.project_removed_with_chats, chats, name)
                        else -> sayMany(R.plurals.project_removed_chats_kept, chats, name)
                    },
                )
            }
            refreshAll()
        }
    }

    // --- Conversations & Streaming Chat ---

    /** A new chat keeps the mode of the chat it was started from; the mode can be changed until the first message. */
    fun newConversation() = startConversation(_state.value.activeMode)

    private fun startConversation(mode: WorkMode?) {
        val c = containerRef ?: return
        launchIo {
            val now = c.clock.nowMs()
            val s = _state.value
            val conv = Conversation(
                id = c.idGenerator.newId("conv"),
                projectId = s.activeProjectId,
                title = NEW_CONVERSATION_TITLE,
                modelId = s.loadedModel?.modelId,
                generationSettings = WorkModes.settingsFor(mode, s.defaultSettings),
                createdAtMs = now,
                updatedAtMs = now,
            )
            if (!done(c.repository.upsertConversation(conv))) return@launchIo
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
        launchIo {
            val conv = c.repository.getConversation(convId) ?: return@launchIo
            // Read again here: a message may have been sent since the tap.
            if (c.repository.getActiveBranchMessages(convId).isNotEmpty()) return@launchIo
            val saved = c.repository.upsertConversation(
                conv.copy(
                    generationSettings = WorkModes.settingsFor(mode, _state.value.defaultSettings),
                    updatedAtMs = c.clock.nowMs(),
                ),
            )
            if (!done(saved)) return@launchIo
            _state.update { if (it.activeConversationId == convId) it.copy(activeMode = mode) else it }
            refreshAll()
        }
    }

    /** Null returns the mode to its default model. */
    fun setModeModel(mode: WorkMode, modelId: String?) {
        val c = containerRef ?: return
        launchIo {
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
        launchIo {
            val msgs = c.repository.getActiveBranchMessages(conversationId)
            val mode = c.repository.getConversation(conversationId)?.generationSettings?.workMode
            _state.update { it.copy(activeConversationId = conversationId, messages = msgs, activeMode = mode) }
        }
    }

    fun renameConversation(conversationId: String, newTitle: String) {
        val c = containerRef ?: return
        if (newTitle.isBlank()) {
            _state.update { it.copy(errorBanner = say(R.string.conversation_title_cannot_be_empty)) }
            return
        }
        launchIo {
            when (val res = c.repository.renameConversation(conversationId, newTitle)) {
                is ElvynResult.Ok -> {
                    _state.update { it.copy(statusBanner = say(R.string.renamed_conversation)) }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun archiveConversation(conversationId: String, archived: Boolean) {
        val c = containerRef ?: return
        launchIo {
            when (val res = c.repository.setConversationArchived(conversationId, archived)) {
                is ElvynResult.Ok -> {
                    if (archived && _state.value.activeConversationId == conversationId) {
                        _state.update { it.copy(activeConversationId = null, messages = emptyList(), activeMode = null) }
                    }
                    _state.update { it.copy(statusBanner = if (archived) say(R.string.conversation_archived) else say(R.string.conversation_restored)) }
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

    @Volatile
    private var latestSearch = ""

    fun searchMessages(query: String) {
        val c = containerRef ?: return
        latestSearch = query
        launchIo {
            val project = _state.value.activeProjectId
            val results = c.repository.searchMessages(query, project, limit = 25)
            // A slower search for older words must not replace the newest results.
            _state.update { if (latestSearch == query && it.activeProjectId == project) it.copy(searchResults = results, similarResults = emptyList()) else it }
            // Asked only once the user stops typing, because it takes longer.
            delay(MEANING_AFTER_MS)
            if (latestSearch != query || !c.meanings.isReady) return@launchIo
            val similar = c.similarMessages(query, project, results)
            _state.update { if (latestSearch == query && it.activeProjectId == project) it.copy(similarResults = similar) else it }
        }
    }

    fun forkFromMessage(messageId: String) {
        val c = containerRef ?: return
        launchIo {
            val convId = _state.value.activeConversationId ?: return@launchIo
            val conv = c.repository.getConversation(convId) ?: return@launchIo
            if (!done(c.repository.upsertConversation(conv.copy(activeLeafMessageId = messageId, updatedAtMs = c.clock.nowMs())))) return@launchIo
            _state.update {
                it.copy(
                    messages = c.repository.getActiveBranchMessages(convId),
                    statusBanner = say(R.string.the_chat_goes_on_from_that_message),
                )
            }
        }
    }

    fun deleteConversation(conversationId: String, deleteLinkedMemories: Boolean = false) {
        val c = containerRef ?: return
        launchIo {
            if (_state.value.streamingConversationId == conversationId) c.generationController.cancelAndAwait()
            if (!done(c.repository.deleteConversation(conversationId, deleteLinkedMemories))) return@launchIo
            c.dropSavedChats(conversationId.takeUnless { deleteLinkedMemories })
            if (_state.value.activeConversationId == conversationId) {
                _state.update { it.copy(activeConversationId = null, messages = emptyList(), activeMode = null) }
            }
            refreshAll()
        }
    }

    fun sendMessage(rawText: String) {
        val photos = _state.value.draftPhotos
        val text = rawText.trim().ifEmpty { if (photos.isEmpty()) return else say(R.string.what_is_in_this_photo) }
        val wish = if (photos.isNotEmpty()) null else PictureWish.of(text) ?: text.takeIf { _state.value.pictureMode }
        if (wish != null && _state.value.makesPictures) return dispatchPicture(text, wish, regenerate = false)
        if (wish != null && !wantsNoPictures) return _state.update { it.copy(composerDraft = text, offersPictures = true) }
        dispatchMessage(text, regenerate = false, photos)
    }

    /** False when the model cannot see yet. Then the user is asked for the file it needs, or told that it cannot. */
    fun mayAddPhoto(): Boolean = when (val sight = _state.value.sight) {
        Sight.Ready -> {
            val room = _state.value.draftPhotos.size < ContextAssembler.MOST_PHOTOS
            if (!room) _state.update { it.copy(errorBanner = say(R.string.a_message_can_hold_photos, ContextAssembler.MOST_PHOTOS)) }
            room
        }
        is Sight.NeedsReader -> {
            _state.update { it.copy(photoReaderRequest = sight) }
            false
        }
        Sight.None -> {
            val seeing = ModelCatalog.entries.filter { it.photoReader != null }.joinToString(", ") { it.displayName.substringBefore(" (") }
            _state.update { it.copy(errorBanner = say(R.string.this_model_cannot_see_photos_these_can, seeing)) }
            false
        }
    }

    fun dismissPhotoReader() = _state.update { it.copy(photoReaderRequest = null) }

    fun downloadPhotoReader(wanted: Sight.NeedsReader) {
        _state.update { it.copy(photoReaderRequest = null) }
        startDownload(DownloadRequest(wanted.reader.downloadUrl, say(R.string.photos_for, wanted.entry.displayName), wanted.entry.id, wanted.reader.expectedSha256, extraFile = wanted.reader.id))
    }

    fun getSearchByMeaning() = ModelCatalog.MEANING.let {
        startDownload(DownloadRequest(it.downloadUrl, say(R.string.search_by_meaning), null, it.expectedSha256, extraFile = it.id))
    }

    fun removeSearchByMeaning() {
        val c = containerRef ?: return
        launchIo {
            c.meanings.remove()
            _state.update { it.copy(findsMeaning = false, similarResults = emptyList(), statusBanner = say(R.string.search_finds_words_only_again)) }
        }
    }

    fun addPhoto(uri: Uri, fromCamera: Boolean = false) {
        launchIo {
            try {
                val photo = DraftPhoto("photo_${UUID.randomUUID()}", Photos.shrink(app.contentResolver, uri))
                _state.update { it.copy(draftPhotos = (it.draftPhotos + photo).take(ContextAssembler.MOST_PHOTOS)) }
            } catch (_: Exception) {
                _state.update { it.copy(errorBanner = say(R.string.this_photo_could_not_be_opened)) }
            } finally {
                if (fromCamera) Photos.deleteCameraPicture(app)
            }
        }
    }

    /** Installed models that this phone can load, the biggest first: at night nobody waits for them. */
    fun nightModels(): List<InstalledModel> = _state.value.let { s ->
        s.installedModels.sortedByDescending { it.fileSizeBytes }
            .filter { s.fitOf(it.fileSizeBytes - (it.metadata?.fromStorageBytes ?: 0L), s.defaultSettings.contextLength) !is ModelFit.TooBig }
    }

    /** Stores the question without answering it now. */
    fun leaveForTonight(text: String, model: InstalledModel, readAll: Boolean) {
        val c = containerRef ?: return
        if (text.isBlank()) return
        updateComposerDraft("")
        launchIo {
            val stored = storeQuestion(c, _state.value, text, regenerate = false, modelId = model.id, photos = emptyList())
            if (stored == null) {
                updateComposerDraft(text)
                return@launchIo
            }
            if (!done(c.repository.putNightQuestion(NightQuestion(stored.question.id, model.id, readAll)))) return@launchIo
            NightJobService.schedule(app)
            _state.update { it.copy(activeConversationId = stored.question.conversationId, statusBanner = say(R.string.left_for_the_night_keep_the_phone)) }
            refreshAll()
        }
    }

    fun cancelNightQuestion(messageId: String) {
        val c = containerRef ?: return
        launchIo {
            if (done(c.repository.deleteNightQuestion(messageId))) refreshAll()
        }
    }

    fun dismissOffered() = _state.update { it.copy(offered = null) }

    /** The clock or calendar app was opened with [done]. What the user does there is not known. */
    fun offeredOpened(done: OfferedAction) {
        dismissOffered()
        // Without what it is about, which stays in the chat.
        launchIo { containerRef?.recordAudit("ACTION", "OPENED_" + done.action.javaClass.simpleName.uppercase(), "INFO", "Handed to the phone's own app after a tap") }
    }

    fun noAppForOffered() = showProblem(say(R.string.this_phone_has_no_clock_or_calendar))

    fun removeDraftPhoto(id: String) = _state.update { s -> s.copy(draftPhotos = s.draftPhotos.filterNot { it.id == id }) }

    // --- Pictures that Coco makes ---

    /** Set when the offer was turned down. Then such a message goes to the chat model, which may at least describe it. */
    private var wantsNoPictures = false

    val pictures = PictureActions(
        ask = { _state.update { if (it.makesPictures) it.copy(pictureMode = true) else it.copy(offersPictures = true) } },
        doNotAsk = { _state.update { it.copy(pictureMode = false) } },
        download = ::downloadPictures,
        dismissOffer = {
            wantsNoPictures = true
            _state.update { it.copy(offersPictures = false) }
        },
        remove = ::removePictures,
        share = { id ->
            passOn(id) { jpeg ->
                val open = Intent.createChooser(Pictures.shareIntent(app, id, jpeg), null).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                withContext(Dispatchers.Main) { app.startActivity(open) }
            }
        },
        save = { id ->
            passOn(id) { jpeg ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    Pictures.save(app, id, jpeg)
                    _state.update { it.copy(statusBanner = say(R.string.picture_saved), errorBanner = null) }
                }
            }
        },
    )

    private fun passOn(id: String, work: suspend (ByteArray) -> Unit) {
        val c = containerRef ?: return
        launchIo {
            try {
                work(c.repository.getPhoto(id) ?: return@launchIo)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showProblem(say(R.string.this_picture_could_not_be_passed_on, e.message.orEmpty()))
            }
        }
    }

    private fun downloadPictures() {
        _state.update { it.copy(offersPictures = false) }
        val memory = containerRef?.phoneMemory() ?: return
        if (ModelFit.onThisPhone(PictureEngine.MEMORY_BYTES, 0, memory) is ModelFit.TooBig) return showProblem(say(R.string.this_phone_is_too_small_for_pictures))
        val painter = ModelCatalog.PICTURES.painter
        startDownload(DownloadRequest(painter.downloadUrl, say(R.string.pictures), null, painter.expectedSha256, extraFile = ModelCatalog.PICTURES_ID))
    }

    private fun removePictures() {
        val c = containerRef ?: return
        if (_state.value.isBusy) return showProblem(say(R.string.wait_until_coco_is_done))
        launchIo {
            c.modelStorage.removePictures(ModelCatalog.PICTURES)
            _state.update { it.copy(makesPictures = false, pictureMode = false, statusBanner = say(R.string.the_picture_maker_is_removed)) }
        }
    }

    /** Stores [text] as a message and answers it with a picture of [wish]. The chat model has no part in it. */
    private fun dispatchPicture(text: String, wish: String, regenerate: Boolean) {
        val c = containerRef ?: return
        val before = _state.value
        if (before.isBusy) return
        readAloud.stop()
        val slot = c.generationController.claimTurn() ?: return
        if (!regenerate) {
            updateComposerDraft("")
            _state.update { it.copy(offered = null, pictureMode = false) }
        }
        launchIo {
            try {
                val turn = storeQuestion(c, before, text, regenerate, before.loadedModel?.modelId, emptyList())
                if (turn == null) {
                    if (!regenerate && _state.value.composerDraft.isEmpty()) updateComposerDraft(text)
                    refreshAll()
                    return@launchIo
                }
                _state.update {
                    // Someone who opened another chat meanwhile stays there.
                    if (it.activeConversationId != before.activeConversationId) it.copy(errorBanner = null)
                    else it.copy(activeConversationId = turn.question.conversationId, messages = turn.before + turn.question, errorBanner = null, statusBanner = null)
                }
                val started = c.generationController.startPicture(slot, turn.question, unfinished = say(R.string.the_picture_was_not_finished)) { onProgress -> c.pictureOf(wish, onProgress) }
                if (!done(started)) refreshAll()
            } finally {
                c.generationController.releaseTurn(slot)
            }
        }.invokeOnCompletion {
            // Also covers a start that was cancelled before its first line ran.
            c.generationController.releaseTurn(slot)
        }
    }

    /** The stored copy of a photo in the chat. */
    suspend fun loadPhoto(id: String): ByteArray? = withContext(Dispatchers.IO) { containerRef?.repository?.getPhoto(id) }

    /** Answers the last question again. The old answer stays stored beside the new one but is not sent to the model. */
    fun regenerateLast() {
        val question = ChatTurnPlanner.regenerate(_state.value.messages)?.question ?: return
        if (_state.value.messages.lastOrNull()?.isPicture == true && _state.value.makesPictures) {
            return dispatchPicture(question.content, PictureWish.of(question.content) ?: question.content, regenerate = true)
        }
        dispatchMessage(question.content, regenerate = true)
    }

    /** Goes on with the last reply where it ended, in the same message. */
    fun goOnWithLast() {
        val branch = _state.value.messages
        val reply = branch.lastOrNull()?.takeIf(ChatTurnPlanner::canGoOn) ?: return
        val question = ChatTurnPlanner.regenerate(branch)?.question ?: return
        dispatchMessage(question.content, regenerate = true, begun = reply)
    }

    // --- Lock ---

    fun appLeft() {
        finishListening() // Android would take the microphone away anyway
        lock.left()
    }

    fun appReturned() = _state.update { if (it.appLock && lock.isDue()) it.copy(locked = true) else it }

    fun unlocked() = _state.update { it.copy(locked = false) }

    /** Only after the user has shown that the lock can be opened. */
    fun setAppLock(enabled: Boolean) {
        val c = containerRef ?: return
        launchIo {
            c.repository.setSetting(KEY_APP_LOCK, enabled.toString())
            _state.update { it.copy(appLock = enabled) }
        }
    }

    // --- Handed over by other apps ---

    fun receive(shared: SharedInput) {
        viewModelScope.launch {
            // The app may just have been started for this.
            _state.first { !it.isInitializing && it.onboardingCompleted == true }
            when (shared) {
                is SharedInput.Words -> updateComposerDraft(SharedInput.addTo(_state.value.composerDraft, shared.text))
                is SharedInput.Photos -> if (mayAddPhoto()) shared.uris.take(ContextAssembler.MOST_PHOTOS).forEach { addPhoto(it) }
                is SharedInput.Document ->
                    if (withContext(Dispatchers.IO) { queryDisplayName(shared.uri) }?.endsWith(".gguf", ignoreCase = true) == true) {
                        importGgufFromUri(shared.uri)
                        _state.update { it.copy(statusBanner = say(R.string.adding_the_model_library_shows_how_far)) }
                    } else {
                        importDocumentFromUri(shared.uri)
                    }
            }
            _state.update { it.copy(chatRequests = it.chatRequests + 1) }
        }
    }

    // --- Voice ---

    /** Reads the reply sentence by sentence as they are finished, so the voice starts long before the text ends. */
    private suspend fun readWhileWritten(c: ElvynContainer, id: String) {
        // A picture has no words until it is there. Until then nothing holds the voice in memory or pauses someone's music.
        if (c.generationController.state.value.picture != null) {
            c.generationController.state.first { !it.isGenerating || it.placeholderMessageId != id }
            val done = withContext(Dispatchers.IO) { _state.value.activeConversationId?.let { c.repository.getActiveBranchMessages(it) } }?.find { it.id == id }
            if (done?.status == MessageStatus.COMPLETE) readAloud.start(id, SpokenText.plain(done.content))
            return
        }
        // A reply that goes on was read up to here before.
        val feed = SentenceFeed(known = _state.value.messages.find { it.id == id }?.content.orEmpty())
        var text = ""
        readAloud.start(id, "", more = true)
        while (readAloud.speaking.value == id && c.generationController.state.value.let { it.isGenerating && it.placeholderMessageId == id }) {
            text = c.generationController.peekLiveText().first
            readAloud.add(id, feed.next(text, ended = false))
            delay(READ_EVERY_MS)
        }
        // The last words may have come after the last look.
        val stored = withContext(Dispatchers.IO) { _state.value.activeConversationId?.let { c.repository.getActiveBranchMessages(it) } }
        stored?.find { it.id == id }?.let { if (it.content.startsWith(text)) text = it.content }
        readAloud.add(id, feed.next(text, ended = true))
        readAloud.finish(id)
    }

    /** Reads a message out, or stops when it is being read. */
    fun toggleReadAloud(message: ChatMessage) {
        if (readAloud.speaking.value == message.id) readAloud.stop()
        else viewModelScope.launch(Dispatchers.Default) { readAloud.start(message.id, SpokenText.plain(message.content)) }
    }

    fun setReadReplies(enabled: Boolean) {
        val c = containerRef ?: return
        if (!enabled) readAloud.stop()
        launchIo {
            c.repository.setSetting(KEY_READ_REPLIES, enabled.toString())
            _state.update { it.copy(readReplies = enabled) }
        }
    }

    fun getNaturalVoice() = ModelCatalog.VOICE.let {
        startDownload(DownloadRequest(it.downloadUrl, say(R.string.cocos_natural_voice), null, it.expectedSha256, extraFile = it.id))
    }

    /** Chooses a voice and lets it say a sentence. */
    fun chooseVoice(voice: String) {
        val c = containerRef ?: return
        readAloud.stop()
        _state.update { it.copy(voice = voice) }
        launchIo {
            c.repository.setSetting(KEY_VOICE, voice)
            // The own voice does not know every language of the screens.
            val sample = say(R.string.hi_i_am_coco_this_is_how)
            readAloud.start(VOICE_SAMPLE, if (voice == NaturalVoice.OF_THE_PHONE || NaturalText.language(sample) != null) sample else "Hi, I'm Coco. This is how I sound.")
        }
    }

    fun removeNaturalVoice() {
        val c = containerRef ?: return
        readAloud.stop()
        launchIo {
            c.naturalVoice.remove()
            _state.update { it.copy(hasNaturalVoice = c.naturalVoice.isReady, statusBanner = say(R.string.the_voice_of_this_phone_reads_again)) }
        }
    }

    /** Only after the microphone permission was given. */
    fun startListening() {
        readAloud.stop() // or it would hear itself
        voiceInput.start()
    }

    fun finishListening() = voiceInput.finish()

    fun microphoneRefused() = showProblem(say(R.string.coco_pocket_ai_needs_the_microphone_permission))

    override fun onCleared() {
        voiceInput.cancel()
        readAloud.close()
        super.onCleared()
    }

    private fun dispatchMessage(text: String, regenerate: Boolean, photos: List<DraftPhoto> = emptyList(), begun: ChatMessage? = null) {
        val c = containerRef ?: return
        val before = _state.value
        if (before.isBusy) return

        // A mode answers only with its own model, so ask for the download and keep the draft instead of sending.
        val mode = before.activeMode
        val modeModel = mode?.let(before::modelFor)
        if (modeModel is ModeModel.NeedsDownload) {
            _state.update { it.copy(composerDraft = if (regenerate) it.composerDraft else text, modeDownloadRequest = modeModel.entry) }
            return
        }
        // The model may have changed since the photo was picked.
        if (photos.isNotEmpty() && before.sight != Sight.Ready) {
            mayAddPhoto()
            return
        }
        readAloud.stop()
        // Claimed before anything runs, because a second tap can arrive before the first message is stored.
        val slot = c.generationController.claimTurn() ?: return
        val modelToLoad = (modeModel as? ModeModel.Installed)?.takeUnless { it.isLoaded }?.model
        if (modelToLoad != null) _state.update { it.copy(loadingMode = mode) }
        if (!regenerate) {
            updateComposerDraft("")
            _state.update { it.copy(draftPhotos = emptyList(), offered = null) }
        }

        launchIo {
            try {
                answer(c, slot, before, text, regenerate, modelToLoad, photos, begun)
            } finally {
                c.generationController.releaseTurn(slot)
                _state.update { it.copy(loadingMode = if (modelToLoad != null) null else it.loadingMode, reading = null) }
            }
        }.invokeOnCompletion {
            // Also covers a start that was cancelled before its first line ran.
            c.generationController.releaseTurn(slot)
        }
    }

    /** Stores the message, or finds the one to answer again. Returns it with the chat before it, or null after an error. */
    private fun storeQuestion(
        c: ElvynContainer,
        before: ElvynUiState,
        text: String,
        regenerate: Boolean,
        modelId: String?,
        photos: List<DraftPhoto>,
    ): RegeneratePlan? {
        val repo = c.repository
        val now = c.clock.nowMs()
        val conv = before.activeConversationId?.let { repo.getConversation(it) } ?: Conversation(
            id = c.idGenerator.newId("conv"),
            projectId = before.activeProjectId,
            title = text.take(42),
            modelId = modelId,
            generationSettings = before.defaultSettings,
            createdAtMs = now,
            updatedAtMs = now,
        ).also { if (!done(repo.upsertConversation(it))) return null }

        val branch = repo.getActiveBranchMessages(conv.id)
        if (regenerate) return ChatTurnPlanner.regenerate(branch)

        val question = ChatMessage(
            id = c.idGenerator.newId("msg"),
            conversationId = conv.id,
            // The chat's own project, not the one on screen: from the overview a project's chat can be open too.
            projectId = conv.projectId,
            parentMessageId = branch.lastOrNull()?.id,
            role = MessageRole.USER,
            content = text,
            modelId = modelId,
            status = MessageStatus.COMPLETE,
            attachments = photos.map { MessageAttachment(it.id, MessageAttachment.PHOTO, "Photo") },
            createdAtMs = now,
        )
        if (!done(repo.insertWithPhotos(question, photos.associate { it.id to it.jpeg }))) return null
        if (branch.isEmpty() && conv.title == NEW_CONVERSATION_TITLE) {
            done(repo.renameConversation(conv.id, text.take(42)))
        }
        return RegeneratePlan(question, branch)
    }

    private suspend fun answer(
        c: ElvynContainer,
        slot: GenerationSessionController.TurnSlot,
        before: ElvynUiState,
        text: String,
        regenerate: Boolean,
        modelToLoad: InstalledModel?,
        photos: List<DraftPhoto>,
        begun: ChatMessage?,
    ) {
        val repo = c.repository
        if (modelToLoad == null) c.bringModelBack() // it may have made room for a picture
        var activeModel = c.inferenceCoordinator.loadedModel.value
        val turn = storeQuestion(c, before, text, regenerate, modelToLoad?.id ?: activeModel?.modelId, photos)
        if (turn == null) {
            // Nothing was stored, so give the text back unless something new was typed meanwhile.
            if (!regenerate && _state.value.composerDraft.isEmpty()) updateComposerDraft(text)
            _state.update { if (it.draftPhotos.isEmpty()) it.copy(draftPhotos = photos) else it }
            refreshAll()
            return
        }
        val userMsg = turn.question
        val convId = userMsg.conversationId
        val projId = userMsg.projectId
        val proj = projId?.let { repo.getProject(it) }

        // Tier 0 deterministic memory capture with real database receipts.
        // Asking again must not read the message a second time: that would bring back a deleted memory.
        val memOutcome = if (!regenerate) {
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
        val shown = turn.before + userMsg.copy(memoryReceipts = memOutcome.receipts.ifEmpty { userMsg.memoryReceipts }) + listOfNotNull(begun)
        val forgetNotice = memOutcome.forgetRequests.firstOrNull()?.let(::describeForget)
        if (memOutcome.receipts.isNotEmpty()) {
            repo.insertMessage(userMsg.copy(memoryReceipts = memOutcome.receipts), updateActiveLeaf = false)
        }

        val action = if (begun == null) ActionFinder.find(text, LocalDateTime.now()) else null
        _state.update {
            // Someone who opened another chat meanwhile stays there.
            val here = it.activeConversationId == before.activeConversationId
            it.copy(
                activeConversationId = if (here) convId else it.activeConversationId,
                messages = if (here) shown else it.messages,
                offered = action?.let { found -> OfferedAction(convId, found) },
                errorBanner = null,
                statusBanner = if (forgetNotice != null) {
                    forgetNotice
                } else if (memOutcome.pendingReviewCount > 0) {
                    say(R.string.coco_wants_to_remember_something_open_memory)
                } else if (memOutcome.receipts.isNotEmpty()) {
                    say(R.string.coco_will_remember_that)
                } else null,
            )
        }

        if (modelToLoad != null) {
            val settings = repo.getConversation(convId)?.generationSettings ?: _state.value.defaultSettings
            loadInstalledModel(
                c = c,
                model = modelToLoad,
                settings = settings,
                runSmokeTest = !modelToLoad.verificationState.hasLoadedHere(),
                isRestore = false,
            )
            _state.update { it.copy(loadingMode = null) }
            // Read the runtime itself: the user may have unloaded or switched models while this one loaded.
            activeModel = c.inferenceCoordinator.loadedModel.value?.takeIf { it.modelId == modelToLoad.id }
            if (activeModel == null) {
                _state.update {
                    // An error hides the status banner, so the Forget result has to be said here too.
                    val loadError = it.errorBanner ?: say(R.string.your_message_was_saved_but_is_no, modelToLoad.displayName)
                    it.copy(errorBanner = listOfNotNull(forgetNotice, loadError).joinToString(" "))
                }
                refreshAll()
                return
            }
            // Loading the model replaced the Forget result with its own message.
            if (forgetNotice != null) _state.update { it.copy(statusBanner = forgetNotice) }
        }

        if (activeModel == null) {
            _state.update {
                it.copy(errorBanner = listOfNotNull(forgetNotice, say(R.string.your_message_was_saved_but_no_model)).joinToString(" "))
            }
            refreshAll()
            return
        }

        val read = c.readIfTooLong(userMsg.copy(memoryReceipts = memOutcome.receipts.ifEmpty { userMsg.memoryReceipts }), activeModel, wanted = { c.generationController.isClaimed(slot) }) { part, parts ->
            _state.update { it.copy(reading = ReadingProgress(convId, part, parts)) }
        }
        if (read == null) {
            if (c.generationController.isClaimed(slot)) showProblem(say(R.string.the_long_message_was_not_read_to_its_end))
            refreshAll()
            return
        }
        val prompt = TurnPrompt(c, turn.copy(question = read), activeModel, appNote = action?.let { ActionWords.forModel(it, LocalDate.now()) }.orEmpty())
        // The old answer gives way to the new one, also after loading a model has refreshed the list.
        _state.update { if (it.activeConversationId == convId) it.copy(messages = shown) else it }
        val started = c.generationController.startGeneration(
            slot = slot,
            conversationId = convId,
            projectId = projId,
            parentUserMessageId = userMsg.id,
            modelId = activeModel.modelId,
            turns = prompt.turns,
            settings = prompt.settings,
            citations = prompt.citations,
            memoryReceipts = memOutcome.receipts,
            plan = prompt,
            begun = begun,
        )
        if (!done(started)) refreshAll()
    }

    private fun describeForget(outcome: ForgetRequestOutcome): String = when {
        outcome.failed -> say(R.string.your_forget_request_could_not_be_stored)
        outcome.matchCount == 0 -> say(R.string.no_saved_memory_matches_nothing_was_deleted_2, outcome.text.take(60))
        else -> sayMany(R.plurals.forget_may_match, outcome.matchCount)
    }

    fun stopGeneration() {
        readAloud.stop()
        containerRef?.generationController?.stopTurn()
    }

    // --- Memory controls ---

    fun approveMemory(memoryId: String) {
        val c = containerRef ?: return
        launchIo {
            when (val res = c.memoryEngine.approvePending(memoryId)) {
                is ElvynResult.Ok -> {
                    _state.update { it.copy(statusBanner = say(R.string.coco_will_remember_that), mood = PersonaMood.CONTENT) }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun confirmForget(requestId: String, memoryIds: Set<String>) {
        val c = containerRef ?: return
        launchIo {
            when (val res = c.memoryEngine.confirmForget(requestId, memoryIds)) {
                is ElvynResult.Ok -> _state.update {
                    it.copy(statusBanner = sayMany(R.plurals.memories_deleted, res.value.size))
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
            refreshAll()
        }
    }

    fun keepForgetRequestAsMemory(requestId: String) {
        val c = containerRef ?: return
        launchIo {
            when (val res = c.memoryEngine.keepForgetRequestAsMemory(requestId)) {
                is ElvynResult.Ok -> _state.update { it.copy(statusBanner = say(R.string.kept_as_a_memory)) }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
            refreshAll()
        }
    }

    fun rejectMemory(memoryId: String) {
        val c = containerRef ?: return
        launchIo {
            done(c.memoryEngine.rejectPending(memoryId))
            refreshAll()
        }
    }

    fun editMemory(memoryId: String, content: String, pinned: Boolean) {
        val c = containerRef ?: return
        launchIo {
            when (val res = c.memoryEngine.editMemory(memoryId, content, pinned)) {
                is ElvynResult.Ok -> {
                    _state.update { it.copy(statusBanner = say(R.string.the_memory_is_changed)) }
                    refreshAll()
                }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
        }
    }

    fun addManualMemory(content: String, layer: MemoryLayer, projectScoped: Boolean) {
        val c = containerRef ?: return
        if (content.isBlank()) return
        launchIo {
            val projId = if (projectScoped) _state.value.activeProjectId else null
            val out = c.memoryEngine.processTurnTier0("Remember ${content.trim()}", "USER_DIRECT", c.idGenerator.newId("manual"), projId)
            val message = SaveMessages.manualMemory(out)
            _state.update {
                if (out.receipts.isEmpty()) it.copy(errorBanner = message) else it.copy(statusBanner = message, mood = PersonaMood.CONTENT)
            }
            refreshAll()
        }
    }

    fun deleteMemory(memoryId: String) {
        val c = containerRef ?: return
        launchIo {
            if (!done(c.repository.deleteMemoryHard(memoryId))) return@launchIo
            c.dropSavedChats()
            _state.update { it.copy(statusBanner = say(R.string.the_memory_is_deleted)) }
            refreshAll()
        }
    }

    fun loadRevisions(memoryId: String) {
        val c = containerRef ?: return
        launchIo {
            _state.update { it.copy(selectedMemoryRevisions = c.repository.listMemoryRevisions(memoryId)) }
        }
    }

    fun setAutoMemoryCapture(enabled: Boolean) {
        val c = containerRef ?: return
        launchIo {
            c.repository.setSetting("auto_memory_capture", enabled.toString())
            _state.update { it.copy(autoMemoryCapture = enabled) }
        }
    }

    fun exportEncryptedMemories(uri: Uri, passphrase: String) {
        val c = containerRef ?: return
        launchIo {
            _state.update { it.copy(statusBanner = say(R.string.encrypting_the_backup), errorBanner = null) }
            c.repository.checkpointWal()
            val jsonPayload = c.memoryEngine.exportJson().toByteArray(Charsets.UTF_8)
            val pass = passphrase.toCharArray()
            val enc = ExportCrypto.encrypt(jsonPayload, pass)
            pass.fill('\u0000')
            when (enc) {
                is ElvynResult.Err -> _state.update { it.copy(statusBanner = null, errorBanner = enc.error.message) }
                is ElvynResult.Ok -> {
                    try {
                        if (enc.value.size > SafeFiles.MAX_BACKUP_BYTES) throw IOException(say(R.string.the_backup_is_too_large_to_import))
                        val cr = getApplication<Application>().contentResolver
                        SafeFiles.writeAndCheck(
                            enc.value,
                            openOutput = {
                                // Without "t", a longer file that is replaced keeps its old end. Not every app knows "wt".
                                try { cr.openOutputStream(uri, "wt") } catch (_: Exception) { cr.openOutputStream(uri) }
                            },
                            openInput = { cr.openInputStream(uri) },
                        )
                        c.recordAudit("SECURITY", "ENCRYPTED_EXPORT", "INFO", "Exported ${enc.value.size} encrypted bytes.")
                        _state.update { it.copy(statusBanner = say(R.string.encrypted_memory_backup_exported, sizeText(enc.value.size.toLong()))) }
                    } catch (e: Exception) {
                        _state.update { it.copy(statusBanner = null, errorBanner = say(R.string.export_failed, e.message.orEmpty())) }
                    }
                    refreshAll()
                }
            }
        }
    }

    fun importEncryptedMemories(uri: Uri, passphrase: String) {
        val c = containerRef ?: return
        launchIo {
            try {
                val input = getApplication<Application>().contentResolver.openInputStream(uri)
                    ?: throw IOException(say(R.string.the_backup_file_could_not_be_opened))
                val bytes = input.use { SafeFiles.readAtMost(it, SafeFiles.MAX_BACKUP_BYTES) }
                    ?: throw IOException(say(R.string.the_file_is_too_large_to_be))
                val pass = passphrase.toCharArray()
                val dec = ExportCrypto.decrypt(bytes, pass)
                pass.fill('\u0000')
                when (dec) {
                    is ElvynResult.Err -> _state.update { it.copy(errorBanner = dec.error.message) }
                    is ElvynResult.Ok -> {
                        val known = c.repository.listProjects().map { it.id }.toSet()
                        val imported = c.memoryEngine.importJson(String(dec.value, Charsets.UTF_8)) { it in known }
                        when (imported) {
                            is ElvynResult.Ok -> _state.update { it.copy(statusBanner = SaveMessages.memoryImport(imported.value)) }
                            is ElvynResult.Err -> _state.update { it.copy(errorBanner = imported.error.message) }
                        }
                    }
                }
            } catch (e: Exception) {
                _state.update { it.copy(errorBanner = say(R.string.import_failed, e.message.orEmpty())) }
            } catch (_: OutOfMemoryError) {
                _state.update { it.copy(errorBanner = say(R.string.import_failed_the_backup_needs_more_memory)) }
            }
            refreshAll()
        }
    }

    // --- Models ---

    fun importGgufFromUri(uri: Uri) {
        val c = containerRef ?: return
        launchIo {
            val name = queryDisplayName(uri) ?: "imported.gguf"
            val started = c.transfers.startImport(name) { onProgress -> c.modelStorage.importFromSafUri(uri, name, onProgress = onProgress) }
            if (!started) sayTransferIsRunning()
        }
    }

    /** [open] shows the share sheet. */
    fun passModelOn(model: InstalledModel, entry: ModelCatalogEntry, open: (Intent) -> Unit) {
        launchIo {
            val intent = try {
                ModelSharing.intent(app, model, entry)
            } catch (e: Exception) {
                _state.update { it.copy(errorBanner = say(R.string.this_model_cannot_be_sent, e.message.orEmpty())) }
                return@launchIo
            }
            containerRef?.recordAudit("MODEL", "PASSED_ON", "INFO", "Opened the share sheet for ${model.displayName}")
            withContext(Dispatchers.Main) { open(intent) }
        }
    }

    fun downloadCatalogModel(entry: ModelCatalogEntry) {
        startDownload(DownloadRequest(entry.downloadUrl, entry.displayName, catalogId = entry.id, sha256 = entry.expectedSha256))
    }

    fun downloadCustomModelUrl(rawUrl: String, displayName: String, expectedSha256: String) {
        val c = containerRef ?: return
        val normalized = c.modelStorage.normalizeModelDownloadUrl(rawUrl)
        val parsed = try {
            URL(normalized)
        } catch (e: Exception) {
            _state.update { it.copy(errorBanner = say(R.string.this_link_does_not_work, e.message.orEmpty())) }
            return
        }
        if (!parsed.protocol.equals("https", ignoreCase = true)) {
            _state.update { it.copy(errorBanner = say(R.string.the_link_has_to_start_with_https)) }
            return
        }
        val fileName = c.modelStorage.sanitizeFileName(parsed.path.substringAfterLast('/').ifBlank { "custom_model" }).dropLast(".gguf".length)
        startDownload(DownloadRequest(normalized, displayName.trim().ifBlank { fileName }, sha256 = expectedSha256.trim().ifBlank { null }))
    }

    /** The user just agreed to this download, so it may use the network until it is finished or cancelled. */
    private fun startDownload(request: DownloadRequest) {
        val c = containerRef ?: return
        if (c.transfers.startDownload(request)) _state.update { it.copy(errorBanner = null) } else sayTransferIsRunning()
    }

    private fun sayTransferIsRunning() =
        _state.update { it.copy(errorBanner = say(R.string.another_model_is_still_being_added_wait)) }

    fun resumeTransfer() {
        containerRef?.transfers?.resume()
    }

    fun cancelTransfer() {
        containerRef?.transfers?.cancel()
    }

    fun loadModel(
        model: InstalledModel,
        settingsOverride: GenerationSettings? = null,
        runSmokeTest: Boolean = true,
        isRestore: Boolean = false,
    ) {
        val c = containerRef ?: return
        launchIo {
            val s = settingsOverride ?: _state.value.defaultSettings
            val loaded = loadInstalledModel(c, model, s, runSmokeTest, isRestore)
            // Settings that could not load a model must not become the defaults (AUD-020). Restoring only repeats old ones.
            if (loaded && settingsOverride != null && !isRestore) saveDefaultSettingsSync(c, settingsOverride)
        }
    }

    /** Loads [model] with [settings] without changing the saved defaults. Returns whether it is ready to answer. */
    private suspend fun loadInstalledModel(
        c: ElvynContainer,
        model: InstalledModel,
        settings: GenerationSettings,
        runSmokeTest: Boolean,
        isRestore: Boolean,
    ): Boolean {
        when (val res = c.loadModel(model, settings, runSmokeTest, isRestore)) {
            is ElvynResult.Ok -> {
                _state.update {
                    it.copy(statusBanner = say(R.string.is_ready, model.displayName, profileName(res.value.performanceProfile)))
                }
            }
            is ElvynResult.Err -> {
                _state.update { it.copy(errorBanner = res.error.message) }
                refreshAll()
                return false
            }
        }
        refreshAll()
        return true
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
            threads = evicted.threads,
            performanceProfile = evicted.performanceProfile,
        )
        loadModel(match, settingsOverride = restoreSettings, runSmokeTest = false, isRestore = true)
    }

    fun unloadModel() {
        val c = containerRef ?: return
        launchIo {
            val clean = c.inferenceCoordinator.unloadModel("Explicit user unload.")
            c.repository.setActiveModel(null)
            _state.update {
                if (clean) it.copy(statusBanner = say(R.string.the_model_is_closed_your_chats_and))
                else it.copy(errorBanner = say(R.string.the_model_may_still_take_up_memory))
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
        launchIo {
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
        launchIo {
            if (_state.value.loadedModel?.modelId == model.id) {
                c.inferenceCoordinator.unloadModel("Removed active model.")
            }
            if (!c.modelStorage.deleteModelFile(model.filePath)) {
                _state.update { it.copy(errorBanner = say(R.string.could_not_be_deleted_from_storage_so, model.displayName)) }
                refreshAll()
                return@launchIo
            }
            if (!done(c.repository.deleteInstalledModel(model.id))) return@launchIo
            c.deleteUnusedPhotoReaders()
            c.dropSavedChats() // they fit no other model
            _state.update { it.copy(statusBanner = say(R.string.removed_your_chats_and_memories_stay, model.displayName)) }
            refreshAll()
        }
    }

    // --- Factory Reset ---

    fun factoryResetAllData() {
        val c = containerRef ?: return
        if (_state.value.isResetting) return
        _state.update { it.copy(isResetting = true, lastResetReport = null, errorBanner = null) }
        // From here on nothing in this screen can reach the old container, so nothing reads the database while it is
        // closed and deleted (AUD-015).
        val observers = detachContainerObservers()
        containerRef = null
        launchIo {
            observers.joinAll()
            readAloud.stop()
            c.naturalVoice.close()
            val report = c.factoryResetManager.executeReset(
                inferenceCoordinator = c.inferenceCoordinator,
                repository = c.repository,
                modelStorage = c.modelStorage,
                cancelTransfers = { c.transfers.cancelAndAwait(TRANSFER_STOP_TIMEOUT_MS) },
                cancelGeneration = { c.generationController.cancelAndAwait() },
                stopOwnedServices = { /* The transfer service ends with its transfer. */ },
            )
            // Everything on screen is gone, the open project and chat included. Keeping them would aim new chats at them.
            _state.value = ElvynUiState(
                lastResetReport = report,
                statusBanner = if (report.allClean) say(R.string.everything_in_the_app_was_deleted) else say(R.string.not_everything_could_be_deleted_the_report),
                errorBanner = if (report.allClean) null else say(R.string.some_items_of_the_app_could_not),
            )
            // Also after a reset with warnings: the old container has no database and no key any more.
            app.reinitializeAfterFactoryReset()
        }
    }

    fun dismissResetReport() {
        _state.update { it.copy(lastResetReport = null) }
    }

    // --- Documents ---

    fun importDocumentFromUri(uri: Uri) {
        val c = containerRef ?: return
        launchIo {
            val cr = getApplication<Application>().contentResolver
            val name = queryDisplayName(uri) ?: "document.txt"
            val mime = cr.getType(uri) ?: "application/octet-stream"
            val projectId = _state.value.activeProjectId
            _state.update { it.copy(readingDocument = name) }
            val parsed = try {
                val input = cr.openInputStream(uri) ?: throw IOException(say(R.string.the_app_that_holds_it_did_not))
                when (val bytes = input.use { SafeFiles.readAtMost(it, LocalDocumentParser.MAX_FILE_BYTES) }) {
                    null -> c.documentParser.tooLarge(name, mime, projectId)
                    else -> c.documentParser.parseBytes(bytes, name, mime, projectId)
                }
            } catch (e: Exception) {
                _state.update { it.copy(errorBanner = say(R.string.the_file_could_not_be_read, e.message.orEmpty())) }
                return@launchIo
            } finally {
                _state.update { it.copy(readingDocument = null) }
            }
            if (!done(c.repository.insertDocumentWithChunks(parsed.record, parsed.chunks))) return@launchIo
            c.meanings.catchUp()
            val msg = if (parsed.record.parseStatus.name in setOf("OK", "PARTIAL")) {
                say(R.string.coco_can_read_now, name, parsed.record.parseMessage)
            } else {
                say(R.string.could_not_be_read_well, name, parsed.record.parseMessage)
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
        launchIo {
            if (!done(c.repository.deleteDocument(docId))) return@launchIo
            c.dropSavedChats()
            refreshAll()
        }
    }

    // --- Agent tools & approvals ---

    fun runToolQuick(toolName: String, argsJson: String) {
        val c = containerRef ?: return
        launchIo {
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
                is ElvynResult.Ok -> _state.update { it.copy(statusBanner = say(R.string.result, res.value.resultJson.take(180))) }
                is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
            }
            refreshAll()
        }
    }

    fun decideApproval(request: ApprovalRequest, approve: Boolean) {
        val c = containerRef ?: return
        launchIo {
            val answer = if (approve) ApprovalStatus.APPROVED else ApprovalStatus.REJECTED
            if (!c.repository.decideApproval(request.id, answer, c.clock.nowMs())) {
                _state.update { it.copy(errorBanner = say(R.string.this_request_was_already_answered_or_has)) }
            } else if (approve) {
                val res = c.toolExecutor.invoke(
                    ToolCallRequest(
                        callId = c.idGenerator.newId("call"),
                        taskId = request.taskId,
                        idempotencyKey = request.idempotencyKey,
                        toolName = request.toolName,
                        argumentsJson = request.argumentsJson,
                        projectId = request.projectId,
                        origin = "USER_EXPLICIT",
                    ),
                    explicitApprovalId = request.id,
                )
                when (res) {
                    is ElvynResult.Ok -> _state.update { it.copy(statusBanner = say(R.string.done, res.value.summary)) }
                    is ElvynResult.Err -> _state.update { it.copy(errorBanner = res.error.message) }
                }
            } else {
                _state.update { it.copy(statusBanner = say(R.string.rejected_2, request.toolName)) }
            }
            refreshAll()
        }
    }

    fun runWorkspaceBriefTask() {
        val c = containerRef ?: return
        launchIo {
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
                    it.copy(statusBanner = say(R.string.the_check_of_this_workspace_is_done, finalTask.currentStepIndex))
                } else {
                    it.copy(errorBanner = finalTask.errorMessage ?: say(R.string.the_task_ended_early, taskState(finalTask.state)))
                }
            }
            refreshAll()
        }
    }

    // --- Settings ---

    fun setStrictOfflineMode(enabled: Boolean) {
        val c = containerRef ?: return
        launchIo {
            c.setStrictOfflineMode(enabled)
            refreshAll()
        }
    }

    fun applyPerformanceProfile(profile: PerformanceProfile) {
        val c = containerRef ?: return
        launchIo {
            val current = _state.value.defaultSettings
            val updated = current.copy(
                performanceProfile = profile,
                threads = profile.defaultThreadsCap,
            )
            saveDefaultSettingsSync(c, updated)
            _state.update {
                it.copy(statusBanner = say(R.string.is_chosen_it_works_from_the_next, profileName(profile)))
            }
        }
    }

    fun updateDefaultSettings(settings: GenerationSettings) {
        val c = containerRef ?: return
        launchIo {
            saveDefaultSettingsSync(c, settings)
            _state.update { it.copy(statusBanner = say(R.string.the_settings_are_saved)) }
        }
    }

    private fun saveDefaultSettingsSync(c: ElvynContainer, settings: GenerationSettings) {
        c.repository.setSetting("default_gen_settings", settingsJson.encodeToString(settings))
        _state.update { it.copy(defaultSettings = settings) }
    }

    /** Shows why a write failed. Callers stop there instead of reporting something that did not happen. */
    private fun done(result: ElvynResult<*>): Boolean {
        val error = result.errorOrNull() ?: return true
        _state.update { it.copy(errorBanner = error.message) }
        return false
    }

    private fun queryDisplayName(uri: Uri): String? =
        getApplication<Application>().contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }

    private companion object {
        const val KEY_APP_LOCK = "app_lock"
        const val KEY_READ_REPLIES = "read_replies_aloud"
        const val KEY_VOICE = "voice"
        const val VOICE_SAMPLE = "voice-sample"
        const val READ_EVERY_MS = 300L
        const val MEANING_AFTER_MS = 350L

        /** Far below what one database row can hold. A longer draft stays on screen and is only lost if the app is closed. */
        const val MAX_STORED_DRAFT_CHARS = 200_000

        /** A transfer notices that it was cancelled after its current read, which gives up after 30 seconds. */
        const val TRANSFER_STOP_TIMEOUT_MS = 35_000L
    }
}
