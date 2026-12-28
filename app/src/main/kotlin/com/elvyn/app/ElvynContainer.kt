package com.elvyn.app

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import com.elvyn.core.agent.AgentPersistence
import com.elvyn.core.agent.AgentTaskRunner
import com.elvyn.core.agent.AgentTaskStore
import com.elvyn.core.agent.BuiltInSkills
import com.elvyn.core.agent.ToolHandler
import com.elvyn.core.agent.ToolPolicyExecutor
import com.elvyn.core.common.ActionReceipt
import com.elvyn.core.common.AgentStep
import com.elvyn.core.common.AgentTask
import com.elvyn.core.common.ApprovalRequest
import com.elvyn.core.common.ApprovalStatus
import com.elvyn.core.common.AuditEvent
import com.elvyn.core.common.DecisionRecord
import com.elvyn.core.common.DocumentCitation
import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.LastExit
import com.elvyn.core.common.NetworkPurpose
import com.elvyn.core.models.GgufMetadataParser
import com.elvyn.core.models.ModelCatalog
import com.elvyn.core.models.TransferProgress
import java.io.File
import java.net.MalformedURLException
import java.net.URL
import java.security.SecureRandom
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryRetrievalHit
import com.elvyn.core.common.MessageHit
import com.elvyn.core.common.MemoryRelation
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemorySource
import com.elvyn.core.common.ModelResidencyRecord
import com.elvyn.core.common.OfflinePolicy
import com.elvyn.core.common.ChatRoom
import com.elvyn.core.common.PhoneMemory
import com.elvyn.core.common.ExtraFile
import com.elvyn.core.common.RiskTier
import com.elvyn.core.common.RuntimeMemorySnapshot
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.ToolDefinition
import com.elvyn.core.common.ToolParameterSpec
import com.elvyn.core.common.UuidIdGenerator
import com.elvyn.core.database.ElvynDatabaseHelper
import com.elvyn.core.database.ElvynDatabaseRepository
import com.elvyn.core.database.MeaningText
import com.elvyn.core.documents.LocalDocumentParser
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.ModelVerificationState
import com.elvyn.core.inference.EngineLoadConfig
import com.elvyn.core.inference.InferenceCoordinator
import com.elvyn.core.inference.LlamaCppEngine
import com.elvyn.core.inference.LlamaMeaningEngine
import com.elvyn.core.inference.LoadedModelRuntimeInfo
import com.elvyn.core.inference.PhotoPixels
import com.elvyn.core.inference.PhotoSource
import com.elvyn.core.inference.PictureEngine
import com.elvyn.core.inference.PictureResult
import com.elvyn.core.inference.SupertonicEngine
import com.elvyn.core.memory.MemoryEngine
import com.elvyn.core.memory.MemoryStore
import com.elvyn.core.models.ModelStorageManager
import com.elvyn.core.models.PictureFiles
import com.elvyn.core.security.OfflineNetworkGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * Explicit process-scoped dependency container initialized off the main thread by ElvynApplication.
 * Trust boundary: only ModelStorageManager receives OfflineNetworkGate.
 * Inference, memory, documents, and agent modules have zero network access.
 */
class ElvynContainer(
    context: Context,
    val appScope: CoroutineScope,
    val processInstanceId: String = java.util.UUID.randomUUID().toString(),
) {
    private val appContext = context.applicationContext
    val clock = SystemClock
    val idGenerator = UuidIdGenerator
    private val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }

    val dbHelper: ElvynDatabaseHelper = ElvynDatabaseHelper.openEncrypted(appContext)
    val repository = ElvynDatabaseRepository(dbHelper, clock)

    val offlinePolicy = OfflinePolicy(
        initialStrictOffline = repository.getSetting("strict_offline_mode", "true").toBooleanStrictOrNull() ?: true,
        clock = clock,
        idGenerator = idGenerator,
    )
    private val networkGate = OfflineNetworkGate(offlinePolicy)

    val modelStorage = ModelStorageManager(appContext, networkGate, clock, idGenerator)

    private val savedChats = SavedChats(
        folder = modelStorage.storageLayout.savedChatsDir,
        freeBytes = { modelStorage.storageLayout.savedChatsDir.usableSpace },
        key = {
            // Kept in the encrypted database, so it is as safe as the chats and goes with them.
            val stored = repository.getSetting(KEY_SAVED_CHATS, "")
            if (stored.length == 64) stored.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
            else ByteArray(32).also { fresh ->
                SecureRandom().nextBytes(fresh)
                repository.setSetting(KEY_SAVED_CHATS, fresh.joinToString("") { "%02x".format(it) })
            }
        },
    )

    /** Search by what is meant, once the user got the file for it. */
    val meanings = Meanings(
        store = object : MeaningStore {
            override fun unread(limit: Int) = repository.unreadMeanings(limit)
            override fun put(texts: List<Pair<MeaningText, ByteArray>>) { repository.putMeanings(texts) }
            override fun each(kind: String, use: (Long, ByteArray) -> Unit) = repository.forEachMeaning(kind, use)
            override fun clear() { repository.clearMeanings() }
        },
        engine = LlamaMeaningEngine,
        file = modelStorage.extraFile(ModelCatalog.MEANING),
        scope = appScope,
        mayRead = {
            !generationController.state.value.isGenerating &&
                ((appContext as? ElvynApplication)?.phoneHeat ?: 0) < PowerManager.THERMAL_STATUS_MODERATE &&
                systemMemory().let { !it.lowMemory && it.availMem > MEANING_MEMORY_BYTES }
        },
    )

    /** Coco's own voice, once the user got the file for it. */
    val naturalVoice = NaturalVoice(
        engine = SupertonicEngine,
        speaker = PhoneSpeaker(ReadAloud.SPEECH),
        file = modelStorage.extraFile(ModelCatalog.VOICE),
        mayLoad = {
            ((appContext as? ElvynApplication)?.phoneHeat ?: 0) < PowerManager.THERMAL_STATUS_SEVERE &&
                systemMemory().let { !it.lowMemory && it.availMem > VOICE_MEMORY_BYTES }
        },
    )

    /** Messages that say something like [query] and are not in [found] already. */
    fun similarMessages(query: String, projectId: String?, found: List<MessageHit>): List<MessageHit> {
        val known = found.mapTo(HashSet()) { it.message.id }
        return repository.nearMessages(meanings.near(query, "messages", Meanings.FOR_A_LIST), projectId, limit = 10).filter { it.message.id !in known }
    }

    fun findDocumentChunks(query: String, projectId: String?, limit: Int): List<DocumentCitation> = Meanings.together(
        repository.searchDocumentChunksScoped(query, projectId, limit),
        repository.nearDocumentChunks(meanings.near(query, "document_chunks", Meanings.FOR_A_PROMPT), projectId, Meanings.MOST_IN_A_PROMPT),
        limit,
    ) { it.chunkId }

    fun findMemories(query: String, projectId: String?, includeGlobalIdentity: Boolean, limit: Int): List<MemoryRetrievalHit> = Meanings.together(
        repository.searchMemoriesScoped(query, projectId, includeGlobalIdentity, limit),
        repository.nearMemories(meanings.near(query, "memories", Meanings.FOR_A_PROMPT), projectId, includeGlobalIdentity, Meanings.MOST_IN_A_PROMPT),
        limit,
    ) { it.memory.id }

    /**
     * After something was deleted: what a model has read of it goes too. Without [chat] all of them go, because a memory
     * or a document can be in any. Does not wait, because a reply may be running.
     */
    fun dropSavedChats(chat: String? = null) {
        appScope.launch {
            inferenceCoordinator.forgetChat()
            if (chat != null) savedChats.forget(chat) else savedChats.clear()
        }
    }

    /** A photo reader is of no use without a model that reads with it. */
    fun deleteUnusedPhotoReaders() {
        val used = repository.listInstalledModels().mapNotNull { it.catalogId?.let(ModelCatalog::findById)?.photoReader?.id }
        ModelCatalog.entries.mapNotNull { it.photoReader }.filter { it.id !in used }.forEach { modelStorage.extraFile(it).delete() }
    }

    private val photoSource = object : PhotoSource {
        override fun pixels(photoId: String): PhotoPixels? = repository.getPhoto(photoId)?.let(Photos::pixels)

        override fun readerFor(modelId: String): ElvynResult<File> {
            val reader = repository.listInstalledModels().find { it.id == modelId }?.catalogId?.let(ModelCatalog::findById)?.photoReader
                ?: return ElvynResult.Err(ElvynError.Validation(say(R.string.this_model_cannot_see_photos)))
            val file = modelStorage.extraFile(reader)
            if (!file.exists()) return ElvynResult.Err(ElvynError.Validation(say(R.string.the_file_for_seeing_photos_is_missing)))
            // The reader is copied into memory for a moment. Without room for it Android would close the app.
            val memory = phoneMemory()
            if (memory.available < file.length() + PHOTO_WORK_BYTES) {
                return ElvynResult.Err(ElvynError.OutOfMemory(say(R.string.there_is_not_enough_free_memory_to)))
            }
            return ElvynResult.Ok(file)
        }
    }

    private val engine = LlamaCppEngine(photoSource)

    val inferenceCoordinator = InferenceCoordinator(
        phoneMemory = ::phoneMemory,
        engine = engine,
        chatStorage = savedChats,
        chatStampPrefix = "1|${BuildConfig.VERSION_CODE}|${BuildConfig.VERSION_NAME}",
        clock = clock,
        processInstanceId = processInstanceId,
        onResidencyChanged = { rec ->
            try {
                repository.setSetting(KEY_RESIDENCY_RECORD, json.encodeToString(rec))
            } catch (_: Exception) {
                // DB may already be closing during factory reset.
            }
        },
    )

    val generationController = GenerationSessionController(
        appScope = appScope,
        coordinator = inferenceCoordinator,
        store = object : ReplyStore {
            override fun save(message: ChatMessage, updateActiveLeaf: Boolean) = repository.insertMessage(message, updateActiveLeaf)
            override fun savePicture(message: ChatMessage, id: String, jpeg: ByteArray) = repository.insertWithPhotos(message, mapOf(id to jpeg), updateActiveLeaf = false)
        },
        clock = clock,
        ids = idGenerator,
    )

    /** The only user of the network. A request is stored until its download is finished or the user cancels it. */
    val transfers = ModelTransfers(
        scope = appScope,
        keeper = AndroidTransferKeeper(appContext),
        load = {
            repository.getSetting(KEY_DOWNLOAD, "").takeIf { it.isNotBlank() }
                ?.let { try { json.decodeFromString<DownloadRequest>(it) } catch (_: Exception) { null } }
        },
        store = { repository.setSetting(KEY_DOWNLOAD, it?.let(json::encodeToString).orEmpty()) },
        download = ::downloadModel,
        install = ::installModel,
        awaitConnection = { awaitConnection(appContext) },
        announce = { (appContext as? ElvynApplication)?.announce(it) },
    )
    val documentParser = LocalDocumentParser(appContext, clock, idGenerator)
    val factoryResetManager = ElvynFactoryResetManager(appContext)

    val memoryStore: MemoryStore = object : MemoryStore {
        override fun saveMemory(
            memory: MemoryRecord,
            sources: List<MemorySource>,
            reason: String,
            relation: MemoryRelation?,
            decision: DecisionRecord?,
        ) = repository.upsertMemoryWithProvenance(memory, sources, reason, relation, decision)

        override fun saveAll(changes: List<Pair<MemoryRecord, String>>) = repository.upsertMemories(changes)
        override fun getMemory(id: String) = repository.getMemory(id)
        override fun findActiveByEntityKey(entityKey: String, scope: MemoryScope, projectId: String?) =
            repository.findActiveMemoriesByEntityKey(entityKey, scope, projectId)
        override fun searchScoped(query: String, projectId: String?, includeGlobalIdentity: Boolean, limit: Int) =
            findMemories(query, projectId, includeGlobalIdentity, limit)
        override fun listPinnedIdentity() = repository.listPinnedIdentityMemories()
        override fun listAll(includeDeleted: Boolean) = repository.listMemories(includeDeleted = includeDeleted)
        override fun deleteHard(memoryId: String) = repository.deleteMemoryHard(memoryId).also { if (it is ElvynResult.Ok) dropSavedChats() }
        override fun deleteAllHard(memoryIds: List<String>) = repository.deleteMemoriesHard(memoryIds).also { if (it is ElvynResult.Ok) dropSavedChats() }
        override fun listQueuedTasks(limit: Int) = repository.listQueuedExtractions(limit)
        override fun markTaskDone(taskId: String) = repository.updateExtractionStatus(taskId, com.elvyn.core.common.ExtractionStatus.DONE)
        override fun markTaskFailed(taskId: String, error: String) = repository.updateExtractionStatus(taskId, com.elvyn.core.common.ExtractionStatus.FAILED, error)
        override fun markTaskSkipped(taskId: String, reason: String) = repository.updateExtractionStatus(taskId, com.elvyn.core.common.ExtractionStatus.SKIPPED, reason)
    }

    val memoryEngine = MemoryEngine(memoryStore, clock, idGenerator)

    private val agentPersistence = object : AgentPersistence {
        override fun findReceipt(idempotencyKey: String) = repository.findReceiptByIdempotencyKey(idempotencyKey)
        override fun saveReceipt(receipt: ActionReceipt) = repository.insertActionReceipt(receipt)
        override fun saveApproval(request: ApprovalRequest) = repository.upsertApproval(request)
        override fun listApprovals(status: ApprovalStatus?) = repository.listApprovals(status)
    }

    val toolExecutor = ToolPolicyExecutor(
        persistence = agentPersistence,
        handlers = buildSafeTools(),
        clock = clock,
        idGenerator = idGenerator,
    )

    private val agentTaskStore = object : AgentTaskStore {
        override fun saveTask(task: AgentTask) = repository.upsertAgentTask(task)
        override fun getTask(taskId: String) = repository.getAgentTask(taskId)
        override fun saveStep(step: AgentStep) = repository.upsertAgentStep(step)
        override fun listSteps(taskId: String) = repository.listAgentSteps(taskId)
    }

    val agentTaskRunner = AgentTaskRunner(
        taskStore = agentTaskStore,
        executor = toolExecutor,
        clock = clock,
    )

    init {
        // Non-destructively migrate any legacy filesDir/models entries into elvyn/models/installed/.
        val movedPaths = modelStorage.migrateLegacyStorage()
        if (movedPaths.isNotEmpty()) {
            for (mdl in repository.listInstalledModels()) {
                val migrated = movedPaths[mdl.filePath]
                if (migrated != null) {
                    repository.updateInstalledModelPath(mdl.id, migrated)
                }
            }
            recordAudit("STORAGE", "MIGRATE_LAYOUT", "INFO", "Migrated ${movedPaths.size} model file(s) into elvyn/models/installed.")
        }

        Pictures.deleteCopies(appContext)
        val leftovers = modelStorage.removeLeftovers()
        if (leftovers > 0) recordAudit("STORAGE", "REMOVE_LEFTOVERS", "INFO", "Deleted $leftovers unfinished transfer file(s) that nothing could use.")
        // Links saved before AUD-023 was fixed may still carry an access token.
        for (mdl in repository.listInstalledModels()) {
            val clean = modelStorage.withoutSecrets(mdl.sourceLabel)
            if (mdl.sourceLabel.startsWith("https://", ignoreCase = true) && clean != mdl.sourceLabel) {
                repository.upsertInstalledModel(mdl.copy(sourceLabel = clean))
            }
        }

        // Recover any STREAMING placeholder left behind by a crash or OS process kill.
        val recoveredCount = repository.recoverInterruptedStreamingMessages().getOrNull() ?: 0
        if (recoveredCount > 0) {
            recordAudit("RECOVERY", "STREAMING_CLEANUP", "WARN", "Recovered $recoveredCount interrupted message(s).")
        }

        // Detect OS process reclamation using a unique per-process UUID (immune to PID reuse).
        val rawResidency = repository.getSetting(KEY_RESIDENCY_RECORD, "")
        if (rawResidency.isNotBlank()) {
            val prev = try { json.decodeFromString<ModelResidencyRecord>(rawResidency) } catch (_: Exception) { null }
            val differentProcess = prev != null && (
                prev.processInstanceId.isBlank() || prev.processInstanceId != processInstanceId
            )
            if (prev != null && !prev.cleanUnload && !prev.modelId.isNullOrBlank() && differentProcess) {
                val exit = lastExit(prev)
                val name = prev.displayName ?: prev.modelId.orEmpty()
                inferenceCoordinator.markEvictedBySystem(prev.copy(lastReason = LastExit.explain(exit, name, prev.copiedWeights)))
                if (exit.blamesTheModel && prev.copiedWeights) {
                    repository.setSetting(noCopyKey(prev.modelId.orEmpty()), clock.nowMs().toString())
                }
                repository.setActiveModel(null)
                recordAudit(
                    "LIFECYCLE",
                    "EVICTED_BY_SYSTEM",
                    "WARN",
                    "Prior process (pid=${prev.pid}, instance=${prev.processInstanceId.take(8).ifBlank { "legacy" }}) ended without explicit unload; model '${prev.modelId}' reclaimed by OS ($exit).",
                )
            }
        } else {
            repository.setActiveModel(null)
        }

        // Seed built-in progressive-disclosure skills into encrypted DB on startup.
        for (skill in BuiltInSkills.all) {
            repository.upsertSkill(skill)
        }
        if (repository.listNightQuestions().isNotEmpty()) NightJobService.schedule(appContext) // Android forgets jobs at a restart
        // At the start and after every reply there may be something new to read.
        appScope.launch { generationController.state.map { it.isGenerating }.distinctUntilChanged().collect { if (!it) meanings.catchUp() } }
        recordAudit("APP", "STARTUP", "INFO", "Initialized encrypted DB asynchronously; Strict Offline Mode=${offlinePolicy.strictOfflineMode}")
    }

    /**
     * One attempt. The user agreed to this file from this host, and the agreement lasts until the download is finished or
     * cancelled. Every attempt gets a pass of its own, which ends with the attempt.
     */
    private suspend fun downloadModel(request: DownloadRequest, onProgress: (TransferProgress) -> Unit): ElvynResult<InstalledModel> {
        val host = try { URL(request.url).host } catch (e: MalformedURLException) {
            return ElvynResult.Err(ElvynError.Validation(say(R.string.this_link_does_not_work, e.message.orEmpty()), "url"))
        }
        val consent = offlinePolicy.issueUserDownloadConsent(host, NetworkPurpose.MODEL_DOWNLOAD_USER_INITIATED, allowDuringStrictOffline = true)
        val token = when (consent) {
            is ElvynResult.Err -> return consent
            is ElvynResult.Ok -> consent.value
        }
        recordAudit("NETWORK", "USER_DOWNLOAD", "SECURITY", "Connecting to $host for the download of ${request.name}")
        return try {
            val entry = request.catalogId?.let(ModelCatalog::findById)
            val reader = entry?.photoReader?.takeIf { it.id == request.extraFile }
            if (request.extraFile == ModelCatalog.MEANING.id) {
                modelStorage.downloadExtraFile(ModelCatalog.MEANING, GgufMetadataParser.MEANING, request.name, "IBM", "Apache-2.0", token, onProgress)
            } else if (request.extraFile == ModelCatalog.PICTURES_ID) {
                modelStorage.downloadPictures(ModelCatalog.PICTURES, request.name, token, ::preparePictures, onProgress)
            } else if (request.extraFile == ModelCatalog.VOICE.id) {
                modelStorage.downloadExtraFile(ModelCatalog.VOICE, GgufMetadataParser.VOICE, request.name, "Supertone", VOICE_LICENSE, token, onProgress)
            } else if (entry != null && reader != null) {
                modelStorage.downloadExtraFile(reader, GgufMetadataParser.PHOTO_READER, entry.displayName, entry.publisher, entry.license, token, onProgress)
            } else if (request.extraFile != null) {
                ElvynResult.Err(ElvynError.NotFound("File", request.name))
            } else if (entry != null) {
                modelStorage.downloadCatalogModel(entry, token, onProgress)
            } else {
                modelStorage.downloadCustomUrlModel(request.url, request.name, request.sha256, token, onProgress)
            }
        } finally {
            token.revoke()
        }
    }

    /** Waits for a running reply, and leaves the chat model where it is. */
    private suspend fun preparePictures(words: File, letters: File, painter: File, checker: File, into: PictureFiles): String? {
        repeat(PREPARE_TRIES) {
            val done = inferenceCoordinator.alone(PictureEngine.MEMORY_BYTES, mayUnload = it == PREPARE_TRIES - 1 && !generationController.isBusyNow) {
                engine.preparePictures(words, letters, painter, checker, into.words, into.painter).orEmpty()
            }
            if (done != null) {
                rememberModelThatMadeRoom()
                return done.ifEmpty { null }
            }
            delay(PREPARE_PAUSE_MS)
        }
        return say(R.string.there_is_not_enough_free_memory_for_pictures)
    }

    /** Makes one picture. The chat model makes room for it when memory is short, and comes back afterwards. */
    suspend fun makePicture(text: String, seed: Long, onProgress: (Int, Int) -> Boolean): PictureResult {
        val files = modelStorage.pictureFiles
        val made = inferenceCoordinator.alone(PictureEngine.MEMORY_BYTES) { engine.makePicture(files.words, files.painter, text, seed, onProgress) }
        rememberModelThatMadeRoom()
        return made ?: PictureResult.NoMemory
    }

    /** The chat model that had to go for a picture. */
    private val madeRoom = MutableStateFlow<String?>(null)
    private val bringingBack = Mutex()

    private fun rememberModelThatMadeRoom() {
        if (inferenceCoordinator.loadedModel.value != null) return
        val was = repository.listInstalledModels().find { it.isActive } ?: return
        madeRoom.value = was.id
        repository.setActiveModel(null)
        appScope.launch {
            delay(BEFORE_COMING_BACK_MS) // someone who makes one picture often makes another
            if (!generationController.isBusyNow) bringModelBack()
        }
    }

    /** Loads the chat model that made room for a picture, if one did. A message that needs it waits for this. */
    suspend fun bringModelBack() = bringingBack.withLock {
        val id = madeRoom.getAndUpdate { null } ?: return@withLock
        if (inferenceCoordinator.loadedModel.value != null) return@withLock
        val model = repository.listInstalledModels().find { it.id == id } ?: return@withLock
        val settings = try { json.decodeFromString<GenerationSettings>(repository.getSetting("default_gen_settings", "{}")) } catch (_: Exception) { GenerationSettings() }
        loadModel(model, settings, runSmokeTest = false, isRestore = true)
    }

    /** Loads [model] and remembers that it did. Used by the screen and by the work of the night. */
    suspend fun loadModel(model: InstalledModel, settings: GenerationSettings, runSmokeTest: Boolean, isRestore: Boolean): ElvynResult<LoadedModelRuntimeInfo> {
        val fromStorage = model.metadata?.fromStorageBytes ?: 0L
        val automatic = if (settings.ownContextLength != null) null else ChatRoom.automatic(
            weights = File(model.filePath).length() - fromStorage,
            trained = model.metadata?.contextLength,
            profile = settings.performanceProfile,
            memory = phoneMemory(),
            freed = inferenceCoordinator.loadedModel.value?.memoryBytes ?: 0L,
        )
        val config = EngineLoadConfig.fromSettings(settings).copy(
            contextLength = automatic ?: settings.contextLength,
            leastContextLength = automatic?.coerceAtMost(ChatRoom.SMALLEST) ?: settings.contextLength,
            copyWeights = mayCopyWeights(model.id),
            fromStorageBytes = fromStorage,
        )
        val res = inferenceCoordinator.loadOrSwitchModel(
            modelId = model.id,
            filePath = model.filePath,
            contextLength = config.contextLength,
            threads = config.threads,
            runSmokeTest = runSmokeTest,
            configOverride = config,
            displayName = model.displayName,
            isRestore = isRestore,
        )
        when (res) {
            is ElvynResult.Ok -> {
                val hasTrustedHash = !model.sha256.isNullOrBlank() && model.sha256.equals(model.expectedSha256, ignoreCase = true)
                val info = res.value
                repository.upsertInstalledModel(
                    model.copy(
                        verificationState = if (hasTrustedHash) ModelVerificationState.VERIFIED_HASH_AND_LOAD else ModelVerificationState.VERIFIED_LOAD_ONLY,
                        verificationNote = "Loaded via ${info.backendDescription} in ${info.loadTimeMs} ms (ctx=${info.contextLength}, kv=${info.kvCacheType}, RSS=${info.rssMbAfterLoad} MiB).",
                        isActive = true,
                        lastUsedAtMs = clock.nowMs(),
                    ),
                )
                repository.setActiveModel(model.id)
            }
            // The model that was loaded before had to make room first, so none is active now.
            is ElvynResult.Err -> if (inferenceCoordinator.loadedModel.value == null) repository.setActiveModel(null)
        }
        return res
    }

    private fun installModel(model: InstalledModel): ElvynResult<Unit> {
        if (model.metadata?.architecture == GgufMetadataParser.PHOTO_READER) {
            recordAudit("MODEL", "PHOTO_READER_ADDED", "INFO", "${model.displayName} can see photos (${model.fileSizeBytes} bytes)")
            return ElvynResult.Ok(Unit)
        }
        if (model.id == ModelCatalog.MEANING.id) {
            recordAudit("MODEL", "MEANING_ADDED", "INFO", "Search by meaning can be used (${model.fileSizeBytes} bytes)")
            meanings.catchUp()
            return ElvynResult.Ok(Unit)
        }
        if (model.id == ModelCatalog.PICTURES_ID) {
            recordAudit("MODEL", "PICTURES_ADDED", "INFO", "Coco can make pictures (${model.fileSizeBytes} bytes)")
            return ElvynResult.Ok(Unit)
        }
        if (model.id == ModelCatalog.VOICE.id) {
            recordAudit("MODEL", "VOICE_ADDED", "INFO", "Coco has a voice of its own (${model.fileSizeBytes} bytes)")
            naturalVoice.arrived()
            return ElvynResult.Ok(Unit)
        }
        val same = model.sha256?.let { sha -> repository.listInstalledModels().find { it.sha256.equals(sha, ignoreCase = true) && it.id != model.id } }
        if (same != null && same.filePath != model.filePath && File(same.filePath).exists()) {
            // A second copy would only take gigabytes.
            File(model.filePath).delete()
            return ElvynResult.Err(ElvynError.Conflict(say(R.string.is_on_this_phone_already_the_second, same.displayName)))
        }
        val saved = repository.upsertInstalledModel(model)
        if (saved is ElvynResult.Err) return saved
        recordAudit("MODEL", "ADDED", "INFO", "Added ${model.displayName} (${model.fileSizeBytes} bytes) from ${model.publisher}")
        return ElvynResult.Ok(Unit)
    }

    /** The photo readers on this phone, by [ExtraFile.id]. */
    fun installedPhotoReaders(): Set<String> =
        ModelCatalog.entries.mapNotNull { it.photoReader }.filter { modelStorage.extraFile(it).exists() }.map { it.id }.toSet()

    fun setStrictOfflineMode(enabled: Boolean) {
        offlinePolicy.setStrictOfflineMode(enabled)
        repository.setSetting("strict_offline_mode", enabled.toString())
        recordAudit("SECURITY", "STRICT_OFFLINE_TOGGLE", "SECURITY", "strict_offline_mode=$enabled")
    }

    fun recordAudit(category: String, action: String, severity: String, detail: String) {
        repository.recordAuditEvent(
            AuditEvent(idGenerator.newId("aud"), category, action, severity, detail, clock.nowMs()),
        )
    }

    private fun systemMemory() = ActivityManager.MemoryInfo().also {
        (appContext.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.getMemoryInfo(it)
    }

    fun phoneMemory(): PhoneMemory = systemMemory().let {
        PhoneMemory(total = it.totalMem, available = it.availMem, appLimit = PhoneMemory.appLimit(it.totalMem, Build.VERSION.SDK_INT))
    }

    /** What Android wrote down about the end of the process that had [previous] loaded. Android 11 and later keep this. */
    private fun lastExit(previous: ModelResidencyRecord): LastExit {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || previous.pid <= 0) return LastExit.ORDINARY
        val manager = appContext.getSystemService(ActivityManager::class.java) ?: return LastExit.ORDINARY
        // A process id is used again later, so an exit from before the model was loaded belongs to somebody else.
        val info: ApplicationExitInfo = manager.getHistoricalProcessExitReasons(appContext.packageName, previous.pid, 1)
            .firstOrNull { it.timestamp >= previous.lastTransitionMs } ?: return LastExit.ORDINARY
        return LastExit.of(info.reason, info.description, info.importance)
    }

    /**
     * Whether [modelId] may be copied into the faster layout. After Android closed the app over such a copy it is loaded
     * from its file alone for a week: slower, but it does not end the same way again.
     */
    fun mayCopyWeights(modelId: String): Boolean {
        val closedAt = repository.getSetting(noCopyKey(modelId), "").toLongOrNull() ?: return true
        return clock.nowMs() - closedAt !in 0..WITHOUT_COPY_MS
    }

    private fun noCopyKey(modelId: String) = "without_copy_since_$modelId"

    fun captureMemorySnapshot(): RuntimeMemorySnapshot {
        val sysInfo = systemMemory()
        val memInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(memInfo)
        val runtime = Runtime.getRuntime()
        val javaUsedMb = ((runtime.totalMemory() - runtime.freeMemory()) / (1024L * 1024L)).coerceAtLeast(0L)
        val nativeAllocMb = (Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)).coerceAtLeast(0L)
        val trim = inferenceCoordinator.lastTrimLevel
        return RuntimeMemorySnapshot(
            vmRssMb = inferenceCoordinator.currentRssMb(),
            vmHwmMb = inferenceCoordinator.peakRssMb(),
            nativeHeapAllocatedMb = nativeAllocMb,
            javaHeapUsedMb = javaUsedMb,
            totalPssMb = (memInfo.totalPss / 1024).toLong(),
            systemTotalRamMb = sysInfo.totalMem / (1024L * 1024L),
            systemAvailRamMb = sysInfo.availMem / (1024L * 1024L),
            lowMemory = sysInfo.lowMemory,
            lastTrimLevel = trim,
            lastTrimLabel = trim?.let(::trimLevelLabel),
            lastTrimAtMs = inferenceCoordinator.lastTrimAtMs,
        )
    }

    private fun trimLevelLabel(level: Int): String = when (level) {
        ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN -> "UI_HIDDEN"
        ComponentCallbacks2.TRIM_MEMORY_BACKGROUND -> "BACKGROUND"
        @Suppress("DEPRECATION")
        ComponentCallbacks2.TRIM_MEMORY_MODERATE -> "MODERATE (legacy)"
        @Suppress("DEPRECATION")
        ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> "COMPLETE (legacy)"
        @Suppress("DEPRECATION")
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE -> "RUNNING_MODERATE (legacy)"
        @Suppress("DEPRECATION")
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW -> "RUNNING_LOW (legacy)"
        @Suppress("DEPRECATION")
        ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL -> "RUNNING_CRITICAL (legacy)"
        else -> "LEVEL_$level"
    }

    private fun buildSafeTools(): Map<String, ToolHandler> = mapOf(
        "calculator" to ToolPolicyExecutor.calculatorTool(),
        "date_time" to ToolPolicyExecutor.dateTimeTool(),
        "search_memory" to object : ToolHandler {
            override val definition = ToolDefinition(
                name = "search_memory",
                description = "Search persistent memories scoped strictly to the active project and global identity.",
                riskTier = RiskTier.READ_ONLY_LOCAL,
                parameters = listOf(ToolParameterSpec("query", "string", true, "Keywords to search", maxLength = 200)),
            )
            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                val q = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val hits = findMemories(q, projectId, includeGlobalIdentity = true, limit = 8)
                val out = hits.map { "[${it.memory.layer.label}] ${it.memory.content} (id=${it.memory.id})" }
                return ElvynResult.Ok(json.encodeToString(out) to null)
            }
        },
        "search_conversations" to object : ToolHandler {
            override val definition = ToolDefinition(
                name = "search_conversations",
                description = "Search saved conversation messages of the active project, or of every chat when no project is active.",
                riskTier = RiskTier.READ_ONLY_LOCAL,
                parameters = listOf(ToolParameterSpec("query", "string", true, "Keywords to search", maxLength = 200)),
            )
            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                val q = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val byWords = repository.searchMessages(q, projectId, limit = 8)
                val hits = (byWords + similarMessages(q, projectId, byWords)).take(8)
                val out = hits.map { hit ->
                    // The same rule as the search on screen (AUD-014).
                    val source = if (projectId == null) " (${hit.projectName?.let { "project $it" } ?: "no project"})" else ""
                    "${hit.message.role.name}$source: ${hit.message.content.take(200)}"
                }
                return ElvynResult.Ok(json.encodeToString(out) to null)
            }
        },
        "search_documents" to object : ToolHandler {
            override val definition = ToolDefinition(
                name = "search_documents",
                description = "Search indexed local document chunks scoped strictly to the active project.",
                riskTier = RiskTier.READ_ONLY_LOCAL,
                parameters = listOf(ToolParameterSpec("query", "string", true, "Keywords to search", maxLength = 200)),
            )
            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                val q = args["query"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val hits = findDocumentChunks(q, projectId, limit = 6)
                return ElvynResult.Ok(json.encodeToString(hits) to null)
            }
        },
        "get_project_context" to object : ToolHandler {
            override val definition = ToolDefinition(
                name = "get_project_context",
                description = "Read metadata and instructions for the active project workspace.",
                riskTier = RiskTier.READ_ONLY_LOCAL,
                parameters = emptyList(),
            )
            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                val proj = projectId?.let { repository.getProject(it) }
                    ?: return ElvynResult.Ok("""{"project":null}""" to null)
                return ElvynResult.Ok(json.encodeToString(proj) to null)
            }
        },
        "save_memory_note" to object : ToolHandler {
            override val definition = ToolDefinition(
                name = "save_memory_note",
                description = "Save a note into persistent memory (reversible local write with provenance receipt).",
                riskTier = RiskTier.REVERSIBLE_LOCAL_WRITE,
                supportsUndo = true,
                parameters = listOf(ToolParameterSpec("content", "string", true, "Memory content", maxLength = 1000)),
            )
            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                val content = args["content"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val out = memoryEngine.processTurnTier0("Remember $content", "TOOL_RECEIPT", idGenerator.newId("t"), projectId)
                val receipt = out.receipts.firstOrNull()
                    ?: return ElvynResult.Err(ElvynError.Validation("Note skipped (duplicate or unsafe content)."))
                return ElvynResult.Ok(json.encodeToString(receipt) to """{"deleteMemoryId":"${receipt.entityId}"}""")
            }
        },
        "record_decision" to object : ToolHandler {
            override val definition = ToolDefinition(
                name = "record_decision",
                description = "Queue a structured decision memory for review (reversible local write).",
                riskTier = RiskTier.REVERSIBLE_LOCAL_WRITE,
                supportsUndo = true,
                parameters = listOf(
                    ToolParameterSpec("choice", "string", true, "Decision choice", maxLength = 400),
                    ToolParameterSpec("rationale", "string", true, "Reasoning", maxLength = 600),
                ),
            )
            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                val choice = args["choice"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val rationale = args["rationale"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val out = memoryEngine.processTurnTier0("We decided to $choice because $rationale", "USER_DIRECT", idGenerator.newId("d"), projectId)
                val receipt = out.receipts.firstOrNull()
                    ?: return ElvynResult.Err(ElvynError.Validation("Decision skipped (duplicate or unsafe content)."))
                return ElvynResult.Ok(json.encodeToString(receipt) to """{"deleteMemoryId":"${receipt.entityId}"}""")
            }
        },
        "delete_memory" to object : ToolHandler {
            override val definition = ToolDefinition(
                name = "delete_memory",
                description = "Permanently delete a memory record (DESTRUCTIVE — always requires explicit human approval).",
                riskTier = RiskTier.DESTRUCTIVE_LOCAL_WRITE,
                parameters = listOf(ToolParameterSpec("memoryId", "string", true, "Target memory ID", maxLength = 128)),
            )
            override suspend fun execute(args: JsonObject, projectId: String?): ElvynResult<Pair<String, String?>> {
                val id = args["memoryId"]?.jsonPrimitive?.contentOrNull.orEmpty()
                return memoryEngine.deleteFromProject(id, projectId).map { receipt ->
                    json.encodeToString(receipt) to null
                }
            }
        },
    )

    companion object {
        const val KEY_RESIDENCY_RECORD = "model_residency_record"
        const val VOICE_LICENSE = "OpenRAIL-M"

        /** The voice takes about 200 MB while it reads (ADR-050). */
        private const val VOICE_MEMORY_BYTES = 450L * 1024 * 1024

        /** The search model needs far less, but nothing here may push out the user's other apps. */
        private const val MEANING_MEMORY_BYTES = 700L * 1024 * 1024
        private const val KEY_DOWNLOAD = "download_in_progress"
        private const val KEY_SAVED_CHATS = "saved_chats_key"
        private const val PHOTO_WORK_BYTES = 200L * 1024 * 1024
        private const val PREPARE_TRIES = 4
        private const val PREPARE_PAUSE_MS = 5_000L
        private const val BEFORE_COMING_BACK_MS = 8_000L
        private const val WITHOUT_COPY_MS = 7L * 24 * 60 * 60 * 1000
    }
}
