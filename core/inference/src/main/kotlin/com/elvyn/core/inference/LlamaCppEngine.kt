package com.elvyn.core.inference

import android.os.Build
import com.elvyn.core.common.Clock
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.HardwareTopologySnapshot
import com.elvyn.core.common.ModelFit
import com.elvyn.core.common.ModelResidencyRecord
import com.elvyn.core.common.PhoneMemory
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.TokenStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

internal interface NativeTokenCallback {
    fun onToken(piece: String): Boolean
}

internal object LlamaNativeBridge {
    val loaded: Boolean by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        try {
            System.loadLibrary("elvyn_llama")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    external fun nativeInit()
    external fun nativeIsModelLoaded(): Boolean
    external fun nativeGetTopologyJson(): String
    external fun nativeSystemInfo(): String
    external fun nativeGetLastErrorMessage(): String
    external fun nativeGetCurrentRssMb(): Long
    external fun nativeGetPeakRssMb(): Long
    external fun nativeInspectGguf(path: String): String
    external fun nativeLoadModel(
        path: String,
        requestedCtx: Int,
        requestedThreads: Int,
        useMmap: Boolean,
        batchSize: Int,
        ubatchSize: Int,
        quantizeKvCache: Boolean,
        flashAttnMode: Int,
        copyWeights: Boolean,
    ): Int
    external fun nativeStopThrough(replyNumber: Long)
    external fun nativeMeaningLoad(path: String, threads: Int): Boolean
    external fun nativeMeaningOf(text: String): ByteArray?
    external fun nativeMeaningFree()
    external fun nativeVoiceLoad(path: String): Int
    external fun nativeVoiceSay(text: String, language: String, voice: String, speed: Float, steps: Int): FloatArray?
    external fun nativeVoiceStop()
    external fun nativeVoiceFree()
    external fun nativePackChat(leastTokens: Int, mostBytes: Long): java.nio.ByteBuffer?
    external fun nativeUnpackChat(bytes: java.nio.ByteBuffer): Boolean
    external fun nativeAllocate(bytes: Long): java.nio.ByteBuffer?
    external fun nativeFree(bytes: java.nio.ByteBuffer)
    external fun nativeKnowsPhoto(id: String): Boolean
    external fun nativeReadPhoto(id: String, reader: String, rgb: ByteArray, width: Int, height: Int): Int
    external fun nativeGenerateMessages(
        replyNumber: Long,
        roles: Array<String>,
        contents: Array<String>,
        /** The photo ids of each message, one per line. Null when the prompt has no photo. */
        photos: Array<String?>?,
        maxNewTokens: Int,
        timeoutMillis: Long,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        seed: Int,
        enableThinking: Boolean,
        enablePrefixCache: Boolean,
        /** Null only reads what comes before the newest message. */
        callback: NativeTokenCallback?,
    ): Int
    external fun nativeBuildPictureFiles(words: String, letters: String, painter: String, checker: String, toWords: String, toPainter: String): String?
    external fun nativeMakePicture(words: String, painter: String, text: String, seed: Long, rgb: ByteArray, listener: NativePictureListener): Int
    external fun nativeSetHeat(heat: Int)
    external fun nativeMeasureSpeedJson(replyNumber: Long, readTokens: Int, writeTokens: Int): String
    external fun nativeGetLastMetricsJson(): String
    external fun nativeUnload()
    external fun nativeShutdown()
}

/**
 * Real llama.cpp v1.2.0 CPU inference engine backed by libelvyn_llama.so (ARM64 KleidiAI or x86_64 SSE4.2).
 * Native library loading is deferred via lazy initialization so cold startup never stalls the first UI frame.
 * Native pointers never leave C++.
 */
class LlamaCppEngine(private val photos: PhotoSource? = null) : InferenceEngine, PictureEngine {
    @Volatile
    private var loadedModelId = ""

    @Volatile
    private var backendInited = false
    private var heat = 0 // guarded by this
    private val replyNumbers = ReplyNumbers()

    private fun ensureNativeInit(): Boolean {
        if (!LlamaNativeBridge.loaded) return false
        if (!backendInited) {
            synchronized(this) {
                if (!backendInited) {
                    LlamaNativeBridge.nativeInit()
                    LlamaNativeBridge.nativeSetHeat(heat)
                    backendInited = true
                }
            }
        }
        return true
    }

    override fun isNativeAvailable(): Boolean = LlamaNativeBridge.loaded

    override fun isModelLoaded(): Boolean =
        backendInited && LlamaNativeBridge.loaded && LlamaNativeBridge.nativeIsModelLoaded()

    override fun systemInfo(): String =
        if (ensureNativeInit()) LlamaNativeBridge.nativeSystemInfo() else "native library unavailable"

    override fun hardwareTopology(): HardwareTopologySnapshot? {
        if (!ensureNativeInit()) return null
        return try {
            val obj = JSONObject(LlamaNativeBridge.nativeGetTopologyJson())
            val abi = obj.optString("abi", Build.SUPPORTED_ABIS.firstOrNull() ?: "unknown")
            val kleidi = obj.optBoolean("kleidiAiEnabled", false)
            HardwareTopologySnapshot(
                abi = abi,
                totalCores = obj.optInt("totalCores", Runtime.getRuntime().availableProcessors()),
                perfCores = obj.optInt("perfCores", 0),
                efficiencyCores = obj.optInt("efficiencyCores", 0),
                maxFreqKhz = obj.optLong("maxFreqKhz", 0L),
                minFreqKhz = obj.optLong("minFreqKhz", 0L),
                recommendedThreads = obj.optInt("recommendedThreads", 4),
                kleidiAiEnabled = kleidi,
                vulkanAvailable = false,
                npuAvailable = false,
                sharedSystemMemory = true,
                acceleratorNote = if (kleidi) {
                    "ARM64 CPU + KleidiAI active (shared system RAM). Vulkan and vendor NPU LLM SDKs remain disabled until verified on device."
                } else {
                    "CPU backend active on $abi (shared system RAM). Vulkan and vendor NPU LLM SDKs remain disabled."
                },
            )
        } catch (_: Exception) {
            null
        }
    }

    override fun currentRssMb(): Long =
        if (LlamaNativeBridge.loaded) LlamaNativeBridge.nativeGetCurrentRssMb() else 0L

    override fun peakRssMb(): Long =
        if (LlamaNativeBridge.loaded) LlamaNativeBridge.nativeGetPeakRssMb() else 0L

    override fun inspectGgufJson(filePath: String): ElvynResult<String> {
        if (!ensureNativeInit()) {
            return ElvynResult.Err(ElvynError.NativeError(-1, "Native inference library (libelvyn_llama.so) is not loaded on this ABI."))
        }
        val json = LlamaNativeBridge.nativeInspectGguf(filePath)
        return if (json.contains("\"error\"")) {
            ElvynResult.Err(ElvynError.CorruptModel("GGUF inspection failed: $json"))
        } else {
            ElvynResult.Ok(json)
        }
    }

    override suspend fun loadModel(
        modelId: String,
        filePath: String,
        contextLength: Int,
        threads: Int,
    ): ElvynResult<LoadedModelRuntimeInfo> = loadModelConfigured(
        modelId = modelId,
        filePath = filePath,
        config = EngineLoadConfig(contextLength = contextLength, threads = threads),
    )

    override suspend fun loadModelConfigured(
        modelId: String,
        filePath: String,
        config: EngineLoadConfig,
    ): ElvynResult<LoadedModelRuntimeInfo> {
        if (!ensureNativeInit()) {
            return ElvynResult.Err(ElvynError.NativeError(-1, "Native inference library (libelvyn_llama.so) is unavailable on this ABI."))
        }
        val rc = LlamaNativeBridge.nativeLoadModel(
            path = filePath,
            requestedCtx = config.contextLength,
            requestedThreads = config.threads,
            useMmap = config.useMmap,
            batchSize = config.batchSize,
            ubatchSize = config.ubatchSize,
            quantizeKvCache = config.quantizeKvCache,
            flashAttnMode = config.flashAttentionMode,
            copyWeights = config.copyWeights,
        )
        if (rc != 0) {
            return ElvynResult.Err(mapNativeError(rc))
        }
        loadedModelId = modelId
        val nativeConfirmed = LlamaNativeBridge.nativeIsModelLoaded()
        if (!nativeConfirmed) {
            return ElvynResult.Err(ElvynError.NativeError(-3, "Native load returned OK, but native runtime reports no active model."))
        }
        val metrics = parseMetrics(LlamaNativeBridge.nativeGetLastMetricsJson())
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: System.getProperty("os.arch") ?: "unknown"
        val sysInfo = LlamaNativeBridge.nativeSystemInfo()
        val backendDesc = when {
            sysInfo.contains("KLEIDIAI", ignoreCase = true) ->
                "llama.cpp ($abi / CPU + KleidiAI)"
            abi == "x86_64" -> "llama.cpp (x86_64 CPU SSE4.2)"
            else -> "llama.cpp ($abi CPU)"
        } + if (config.copyWeights) "" else ", without the fast copy because memory is short"
        return ElvynResult.Ok(
            LoadedModelRuntimeInfo(
                modelId = modelId,
                modelPath = filePath,
                contextLength = metrics.contextLength,
                threads = metrics.threads,
                loadTimeMs = metrics.stats.loadTimeMs,
                rssMbAfterLoad = metrics.currentRssMb,
                backendDescription = backendDesc,
                performanceProfile = config.performanceProfile,
                kvCacheType = metrics.kvCacheType,
                flashAttentionEnabled = metrics.flashAttentionEnabled,
                batchSize = metrics.batchSize,
                ubatchSize = metrics.ubatchSize,
                useMmap = metrics.useMmap,
                prefixCacheEnabled = config.enablePrefixCache,
                nativeVerifiedLoaded = nativeConfirmed,
                copiedWeights = config.copyWeights,
                memoryBytes = File(filePath).length() - config.fromStorageBytes,
            ),
        )
    }

    override suspend fun unloadModel() {
        if (backendInited && LlamaNativeBridge.loaded) {
            cancelGeneration()
            LlamaNativeBridge.nativeUnload()
        }
    }

    override fun cancelGeneration() {
        val newest = replyNumbers.stopAll()
        if (backendInited && LlamaNativeBridge.loaded) LlamaNativeBridge.nativeStopThrough(newest)
    }

    /** Does not load the native library for this: it learns the heat when it starts. */
    override fun setHeat(status: Int) = synchronized(this) {
        heat = status
        if (backendInited) LlamaNativeBridge.nativeSetHeat(status)
    }

    override fun measureSpeed(): List<CoreSpeed> {
        if (!isModelLoaded()) return emptyList()
        val rows = JSONArray(LlamaNativeBridge.nativeMeasureSpeedJson(replyNumbers.next(), SPEED_CHECK_READ, SPEED_CHECK_WRITE))
        return List(rows.length()) { i ->
            rows.getJSONObject(i).let { CoreSpeed(it.getString("name"), it.getDouble("read"), it.getDouble("write")) }
        }
    }

    override fun generate(
        systemPrompt: String,
        userPrompt: String,
        settings: GenerationSettings,
    ): Flow<GenerationEvent> = generateMessages(
        listOfNotNull(systemPrompt.takeIf { it.isNotEmpty() }?.let { PromptTurn("system", it) }, PromptTurn("user", userPrompt)),
        settings,
    )

    /** The reply counts as asked for as soon as this returns, so Stop works even while it waits for its turn. */
    override fun generateMessages(
        turns: List<PromptTurn>,
        settings: GenerationSettings,
    ): Flow<GenerationEvent> = replyStream(settings, LlamaReply(turns, settings))

    /**
     * Must return the stream itself. The coordinator starts it on the native thread, and any flow around it would be
     * collected on that same blocked thread: text would arrive only at the end, and a long reply never (AUD-001).
     */
    internal fun replyStream(settings: GenerationSettings, native: NativeReply): Flow<GenerationEvent> =
        nativeReplyStream(replyNumbers.next(), replyNumbers, settings, native)

    override fun packChat(leastTokens: Int, mostBytes: Long): NativeBytes? =
        if (!ensureNativeInit()) null else LlamaNativeBridge.nativePackChat(leastTokens, mostBytes)?.let { NativeBytes(it, LlamaNativeBridge::nativeFree) }

    override fun allocate(bytes: Long): NativeBytes? =
        if (!ensureNativeInit()) null else LlamaNativeBridge.nativeAllocate(bytes)?.let { NativeBytes(it, LlamaNativeBridge::nativeFree) }

    override fun unpackChat(bytes: NativeBytes): Boolean = LlamaNativeBridge.nativeUnpackChat(bytes.buffer)

    override fun readAhead(turns: List<PromptTurn>, settings: GenerationSettings): () -> Unit {
        val number = replyNumbers.next()
        return {
            // Once a newer reply was asked for, this text is no longer the end of the chat.
            if (replyNumbers.isNewest(number) && !replyNumbers.isStopped(number) && ensureNativeInit()) LlamaReply(turns, settings).callNative(number, null)
        }
    }

    override fun preparePictures(words: File, letters: File, painter: File, checker: File, toWords: File, toPainter: File): String? =
        if (!ensureNativeInit()) NO_LIBRARY
        else LlamaNativeBridge.nativeBuildPictureFiles(words.path, letters.path, painter.path, checker.path, toWords.path, toPainter.path)

    override fun makePicture(words: File, painter: File, text: String, seed: Long, onProgress: (Int, Int) -> Boolean): PictureResult {
        if (!ensureNativeInit()) return PictureResult.Failed(NO_LIBRARY)
        val rgb = ByteArray(PictureEngine.SIDE * PictureEngine.SIDE * 3)
        val end = LlamaNativeBridge.nativeMakePicture(
            words.path, painter.path, text, seed, rgb,
            object : NativePictureListener {
                override fun onProgress(done: Int, all: Int): Boolean = onProgress(done, all)
            },
        )
        return pictureResult(end, rgb, LlamaNativeBridge::nativeGetLastErrorMessage)
    }

    private inner class LlamaReply(
        private val turns: List<PromptTurn>,
        private val settings: GenerationSettings,
    ) : NativeReply {
        /** Why the photos of this prompt could not be read. The native side does not know it. */
        private var photoError: ElvynError? = null

        override fun isAvailable(): Boolean = ensureNativeInit()

        override fun generate(number: Long, handler: (String) -> Boolean): Int {
            photoError = readPhotos(turns.flatMap { it.photos }, loadedModelId, photos, LlamaPhotos) { replyNumbers.isStopped(number) }
            photoError?.let { return if (it is ElvynError.Cancelled) NativeStatus.CANCELLED else NativeStatus.PHOTO_MISSING }
            return callNative(
                number,
                object : NativeTokenCallback {
                    override fun onToken(piece: String): Boolean = handler(piece)
                },
            )
        }

        fun callNative(number: Long, callback: NativeTokenCallback?): Int = LlamaNativeBridge.nativeGenerateMessages(
            replyNumber = number,
            roles = Array(turns.size) { turns[it].role },
            contents = Array(turns.size) { turns[it].content },
            photos = if (turns.all { it.photos.isEmpty() }) null else Array(turns.size) { i -> turns[i].photos.takeIf { it.isNotEmpty() }?.joinToString("\n") },
            maxNewTokens = settings.maxNewTokens,
            timeoutMillis = settings.timeoutMillis,
            temperature = settings.temperature,
            topP = settings.topP,
            topK = settings.topK,
            repeatPenalty = settings.repeatPenalty,
            seed = settings.seed,
            enableThinking = settings.enableThinking,
            enablePrefixCache = settings.enablePrefixCache,
            callback = callback,
        )

        override fun stop(number: Long) = LlamaNativeBridge.nativeStopThrough(number)

        override fun metrics(): NativeReplyMetrics {
            val m = parseMetrics(LlamaNativeBridge.nativeGetLastMetricsJson())
            return NativeReplyMetrics(m.stats, m.contextLength, m.effectiveOutputBudget, m.availableContext)
        }

        override fun error(code: Int, metrics: NativeReplyMetrics): ElvynError =
            photoError ?: mapNativeError(code, metrics.stats.promptTokens, metrics.contextLength)
    }

    private object LlamaPhotos : NativePhotos {
        override fun knows(photoId: String) = LlamaNativeBridge.nativeKnowsPhoto(photoId)
        override fun read(photoId: String, reader: File, pixels: PhotoPixels) =
            LlamaNativeBridge.nativeReadPhoto(photoId, reader.path, pixels.rgb, pixels.width, pixels.height)
        override fun lastError() = LlamaNativeBridge.nativeGetLastErrorMessage()
    }

    private data class ParsedMetrics(
        val stats: TokenStats,
        val currentRssMb: Long,
        val contextLength: Int,
        val threads: Int,
        val effectiveOutputBudget: Int = 0,
        val availableContext: Int = 0,
        val batchSize: Int = 256,
        val ubatchSize: Int = 128,
        val kvCacheType: String = "F16",
        val flashAttentionEnabled: Boolean = false,
        val useMmap: Boolean = true,
    )

    private fun parseMetrics(jsonStr: String): ParsedMetrics = try {
        val obj = JSONObject(jsonStr)
        ParsedMetrics(
            stats = TokenStats(
                promptTokens = obj.optInt("promptTokens", 0),
                decodeTokens = obj.optInt("decodeTokens", 0),
                loadTimeMs = obj.optLong("loadTimeMs", 0L),
                ttftMs = obj.optLong("ttftMs", 0L),
                promptEvalMs = obj.optLong("promptEvalMs", 0L),
                decodeMs = obj.optLong("decodeMs", 0L),
                peakRssMb = obj.optLong("peakRssMb", 0L),
                prefixReusedTokens = obj.optInt("prefixReusedTokens", 0),
            ),
            currentRssMb = obj.optLong("currentRssMb", 0L),
            contextLength = obj.optInt("contextLength", 0),
            threads = obj.optInt("threads", 0),
            effectiveOutputBudget = obj.optInt("effectiveOutputBudget", 0),
            availableContext = obj.optInt("availableContext", 0),
            batchSize = obj.optInt("batchSize", 256),
            ubatchSize = obj.optInt("ubatchSize", 128),
            kvCacheType = obj.optString("kvCacheType", "F16"),
            flashAttentionEnabled = obj.optBoolean("flashAttentionEnabled", false),
            useMmap = obj.optBoolean("useMmap", true),
        )
    } catch (_: Exception) {
        ParsedMetrics(TokenStats(), 0L, 0, 0)
    }

    private fun mapNativeError(rc: Int, promptTokens: Int = 0, contextLength: Int = 0): ElvynError {
        val detail = LlamaNativeBridge.nativeGetLastErrorMessage().takeIf { it.isNotBlank() }
        val suffix = if (detail != null) " ($detail)" else ""
        return when (rc) {
            1 -> ElvynError.Validation("No model is loaded.$suffix")
            2 -> ElvynError.CorruptModel("The model file could not be opened.$suffix")
            3 -> ElvynError.OutOfMemory("There is not enough memory for this chat. Choose Save battery in Settings, or a smaller model.$suffix")
            4 -> ElvynError.ContextOverflow(promptTokens, contextLength)
            5 -> ElvynError.Cancelled()
            6 -> ElvynError.NativeError(rc, "The model stopped while writing.$suffix")
            else -> ElvynError.NativeError(rc, "The model stopped with error $rc.$suffix")
        }
    }

    private companion object {
        const val NO_LIBRARY = "Native inference library (libelvyn_llama.so) is unavailable on this ABI."

        /** Enough for a steady number, and about a minute for a 4B model on a phone. */
        const val SPEED_CHECK_READ = 128
        const val SPEED_CHECK_WRITE = 16
    }
}

/**
 * Process-scoped single-flight inference & residency coordinator.
 *
 * Guarantees:
 * - Loaded model stays resident across Activity recreation, screen navigation, and app backgrounding
 *   for as long as Android keeps the process alive.
 * - No idle-unload timers and no automatic unload on ordinary backgrounding or LRU trim callbacks.
 * - Single-active-model switching (unload strictly before next load) prevents double-peak RAM.
 * - Honest state transitions backed by confirmed native load/unload status.
 * - Explicit detection of OS process reclamation (`EVICTED_BY_SYSTEM`) on cold start.
 */
class InferenceCoordinator(
    private val engine: InferenceEngine,
    private val clock: Clock = SystemClock,
    private val processInstanceId: String = java.util.UUID.randomUUID().toString(),
    private val phoneMemory: () -> PhoneMemory? = { null },
    private val onResidencyChanged: ((ModelResidencyRecord) -> Unit)? = null,
    /** Null keeps a chat's place in memory only, until another chat is answered. */
    chatStorage: ChatStorage? = null,
    /** Changes whenever this version of the app could store a chat differently from another. */
    private val chatStampPrefix: String = "",
) {
    private val nativeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "elvyn-native-inference").apply { isDaemon = true }
    }
    private val dispatcher = nativeExecutor.asCoroutineDispatcher()
    private val chats = chatStorage?.let { ChatKeeper(engine, it) { phoneMemory()?.available } }
    private val mutex = Mutex()

    private val _state = MutableStateFlow(InferenceState.UNLOADED)
    val state: StateFlow<InferenceState> = _state.asStateFlow()

    private val _loadedModel = MutableStateFlow<LoadedModelRuntimeInfo?>(null)
    val loadedModel: StateFlow<LoadedModelRuntimeInfo?> = _loadedModel.asStateFlow()

    private val _evictedRecord = MutableStateFlow<ModelResidencyRecord?>(null)
    val evictedRecord: StateFlow<ModelResidencyRecord?> = _evictedRecord.asStateFlow()

    private val _lastError = MutableStateFlow<ElvynError?>(null)
    val lastError: StateFlow<ElvynError?> = _lastError.asStateFlow()

    private val _lifecycleHistory = MutableStateFlow<List<LifecycleTransitionEvent>>(emptyList())
    val lifecycleHistory: StateFlow<List<LifecycleTransitionEvent>> = _lifecycleHistory.asStateFlow()

    @Volatile
    private var appInForeground: Boolean = true

    @Volatile
    var lastTrimLevel: Int? = null
        private set

    @Volatile
    var lastTrimAtMs: Long? = null
        private set

    val isNativeAvailable: Boolean get() = engine.isNativeAvailable()
    fun systemInfo(): String = engine.systemInfo()
    fun hardwareTopology(): HardwareTopologySnapshot? = engine.hardwareTopology()
    fun currentRssMb(): Long = engine.currentRssMb()
    fun peakRssMb(): Long = engine.peakRssMb()
    fun isNativeModelLoaded(): Boolean = engine.isModelLoaded()

    private fun transitionTo(next: InferenceState, modelId: String?, reason: String) {
        val prev = _state.value
        if (prev == next) return
        _state.value = next
        val ev = LifecycleTransitionEvent(clock.nowMs(), prev, next, modelId, reason)
        _lifecycleHistory.update { existing -> (existing + ev).takeLast(30) }
    }

    private fun settledResidentState(): InferenceState =
        if (appInForeground) InferenceState.READY_RESIDENT else InferenceState.BACKGROUND_RESIDENT

    /**
     * Records foreground/background transitions without unloading the resident model.
     */
    fun onAppForegroundChanged(inForeground: Boolean) {
        appInForeground = inForeground
        val current = _state.value
        val activeId = _loadedModel.value?.modelId
        if (activeId == null) return
        when {
            !inForeground && current == InferenceState.READY_RESIDENT ->
                transitionTo(InferenceState.BACKGROUND_RESIDENT, activeId, "App backgrounded; model kept resident in process memory.")
            inForeground && current == InferenceState.BACKGROUND_RESIDENT ->
                transitionTo(InferenceState.READY_RESIDENT, activeId, "App returned to foreground; resident model verified active.")
        }
    }

    /**
     * Called once on cold startup when persisted session metadata shows a model was resident
     * in a previous process that exited without an explicit unload.
     */
    fun markEvictedBySystem(previous: ModelResidencyRecord) {
        if (_loadedModel.value != null) return
        _evictedRecord.value = previous
        transitionTo(
            InferenceState.EVICTED_BY_SYSTEM,
            previous.modelId,
            "Prior process terminated without explicit unload; native RAM was reclaimed by Android.",
        )
    }

    fun dismissEvictionNotice() {
        _evictedRecord.value = null
        if (_state.value == InferenceState.EVICTED_BY_SYSTEM && _loadedModel.value == null) {
            transitionTo(InferenceState.UNLOADED, null, "Eviction notice dismissed.")
        }
    }

    suspend fun inspectGgufJson(path: String): ElvynResult<String> = withContext(dispatcher) {
        engine.inspectGgufJson(path)
    }

    suspend fun loadOrSwitchModel(
        modelId: String,
        filePath: String,
        contextLength: Int,
        threads: Int,
        runSmokeTest: Boolean = false,
        configOverride: EngineLoadConfig? = null,
        displayName: String? = null,
        isRestore: Boolean = false,
    ): ElvynResult<LoadedModelRuntimeInfo> {
        val cfg = configOverride ?: EngineLoadConfig(contextLength = contextLength, threads = threads)
        // Cancel any in-flight generation first so the mutex frees promptly.
        engine.cancelGeneration()
        return mutex.withLock {
            withContext(dispatcher) {
                transitionTo(
                    if (isRestore) InferenceState.RESTORING else InferenceState.LOADING,
                    modelId,
                    if (isRestore) "Restoring previously resident model." else "Loading model into process memory.",
                )
                _lastError.value = null
                _evictedRecord.value = null

                // Before the current model has to go, so a model that is too big changes nothing.
                val fit = phoneMemory()?.let {
                    ModelFit.check(File(filePath).length() - cfg.fromStorageBytes, cfg.contextLength, it, freed = _loadedModel.value?.memoryBytes ?: 0L)
                } ?: ModelFit.Copy
                if (fit is ModelFit.TooBig) {
                    val err = ElvynError.OutOfMemory(fit.reason)
                    _lastError.value = err
                    if (_loadedModel.value != null) {
                        transitionTo(settledResidentState(), _loadedModel.value?.modelId, "The other model is too big for the free memory; kept this one.")
                    } else {
                        transitionTo(InferenceState.ERROR, modelId, "Not loaded: ${err.message}")
                        recordNothingResident("Too big for the free memory.")
                    }
                    return@withContext ElvynResult.Err(err)
                }

                // Unload existing model strictly BEFORE loading next model to avoid double-peak RAM.
                if (_loadedModel.value != null) {
                    putChatAway()
                    engine.unloadModel()
                    _loadedModel.value = null
                }
                val wanted = cfg.copy(copyWeights = cfg.copyWeights && fit is ModelFit.Copy)
                var result = engine.loadModelConfigured(modelId, filePath, wanted)
                var room = wanted.contextLength / 2
                while (result is ElvynResult.Err && result.error is ElvynError.OutOfMemory && room >= wanted.leastContextLength) {
                    result = engine.loadModelConfigured(modelId, filePath, wanted.copy(contextLength = room))
                    room /= 2
                }
                if (result is ElvynResult.Ok) {
                    if (runSmokeTest) {
                        var gotAnyEvent = false
                        var smokeError: ElvynError? = null
                        engine.generate(
                            systemPrompt = "",
                            userPrompt = "Reply with OK.",
                            settings = GenerationSettings(
                                maxNewTokens = 8,
                                temperature = 0f,
                                contextLength = cfg.contextLength,
                                threads = cfg.threads,
                                performanceProfile = cfg.performanceProfile,
                                enablePrefixCache = false,
                            ),
                        ).collect { ev ->
                            when (ev) {
                                is GenerationEvent.Token, is GenerationEvent.Completed -> gotAnyEvent = true
                                is GenerationEvent.Failed -> smokeError = ev.error
                                else -> Unit
                            }
                        }
                        if (smokeError != null || !gotAnyEvent) {
                            engine.unloadModel()
                            val err = smokeError ?: ElvynError.NativeError(-2, "Model smoke test produced no tokens.")
                            _lastError.value = err
                            transitionTo(InferenceState.ERROR, modelId, "Smoke test failed: ${err.message}")
                            recordNothingResident("Smoke test failed; model released.")
                            return@withContext ElvynResult.Err(err)
                        }
                    }
                    _loadedModel.value = result.value
                    transitionTo(settledResidentState(), modelId, "Model loaded and verified resident.")
                    onResidencyChanged?.invoke(
                        ModelResidencyRecord(
                            modelId = modelId,
                            displayName = displayName ?: modelId,
                            filePath = filePath,
                            pid = safePid(),
                            processInstanceId = processInstanceId,
                            contextLength = result.value.contextLength,
                            threads = result.value.threads,
                            performanceProfile = result.value.performanceProfile,
                            cleanUnload = false,
                            copiedWeights = result.value.copiedWeights,
                            lastTransitionMs = clock.nowMs(),
                            lastReason = "Loaded resident in process memory.",
                        ),
                    )
                } else if (result is ElvynResult.Err) {
                    _lastError.value = result.error
                    transitionTo(InferenceState.ERROR, modelId, "Load failed: ${result.error.message}")
                    recordNothingResident("Load failed cleanly.")
                }
                result
            }
        }
    }

    /**
     * Explicit user-initiated unload. Cancels active generation, releases KV cache and native weights,
     * verifies native handle release, and records cleanUnload=true.
     */
    suspend fun unloadModel(reason: String = "Explicit user unload."): Boolean {
        val currentId = _loadedModel.value?.modelId
        engine.cancelGeneration()
        return mutex.withLock {
            withContext(dispatcher) {
                if (_loadedModel.value != null || _state.value != InferenceState.UNLOADED) {
                    transitionTo(InferenceState.UNLOADING, currentId, reason)
                }
                putChatAway()
                engine.unloadModel()
                val stillLoaded = engine.isModelLoaded()
                if (stillLoaded) {
                    val err = ElvynError.NativeError(-4, "Native runtime still reports an active model handle after unload.")
                    _lastError.value = err
                    transitionTo(InferenceState.ERROR, currentId, err.message)
                    false
                } else {
                    _loadedModel.value = null
                    _evictedRecord.value = null
                    transitionTo(InferenceState.UNLOADED, null, reason)
                    recordNothingResident(reason)
                    true
                }
            }
        }
    }

    /**
     * Runs [work] on the engine's own thread while no reply is written. When fewer than [needs] bytes are free, the chat
     * model makes room first; whoever calls this loads it again. Null when that is still not enough, or when the model
     * would have to go and [mayUnload] is false: then nothing was done.
     */
    suspend fun <T : Any> alone(needs: Long, mayUnload: Boolean = true, work: () -> T): T? = mutex.withLock {
        withContext(dispatcher) {
            if (!hasFree(needs)) {
                val model = _loadedModel.value
                if (model == null || !mayUnload) return@withContext null
                transitionTo(InferenceState.UNLOADING, model.modelId, "Making room for a picture.")
                putChatAway()
                engine.unloadModel()
                _loadedModel.value = null
                transitionTo(InferenceState.UNLOADED, null, "Made room for a picture.")
                recordNothingResident("Made room for a picture.")
                if (!hasFree(needs)) return@withContext null
            }
            work()
        }
    }

    /** Also counts the limit that Android 17 has for one app. */
    private fun hasFree(bytes: Long): Boolean {
        val memory = phoneMemory() ?: return true
        val limit = memory.appLimit
        return memory.available >= bytes && (limit == null || (_loadedModel.value?.memoryBytes ?: 0L) + bytes + APP_BYTES <= limit)
    }

    /** Says whether something that was put away still fits. Everything that changes the shape of the model's memory is in it. */
    private fun stamp(model: LoadedModelRuntimeInfo): String =
        listOf(chatStampPrefix, model.modelId, File(model.modelPath).length(), model.kvCacheType, model.flashAttentionEnabled).joinToString("|")

    private fun putChatAway() {
        _loadedModel.value?.let { chats?.putAway(stamp(it)) }
        chats?.forget()
    }

    /** While nobody waits, because Android may close the app: keeps the current chat's place. Waits for a running reply. */
    suspend fun keepChat() = mutex.withLock {
        val model = _loadedModel.value ?: return@withLock
        withContext(dispatcher) { chats?.putAway(stamp(model)) }
    }

    /** After a chat or a memory was deleted: what the model has read of it is not put away any more. */
    suspend fun forgetChat() = mutex.withLock { chats?.forget() }

    /** Without this record the next start would say that Android had reclaimed a model that was never left loaded. */
    private fun recordNothingResident(reason: String) {
        onResidencyChanged?.invoke(
            ModelResidencyRecord(
                modelId = null,
                pid = safePid(),
                processInstanceId = processInstanceId,
                cleanUnload = true,
                lastTransitionMs = clock.nowMs(),
                lastReason = reason,
            ),
        )
    }

    /** Stops every reply asked for so far, including one that is still waiting to start. */
    fun cancelGeneration() {
        engine.cancelGeneration()
    }

    /**
     * Records Android memory-trim callbacks for honest diagnostics WITHOUT silently unloading
     * the resident model on ordinary backgrounding or legacy LRU cache callbacks.
     */
    fun recordMemoryTrim(level: Int) {
        lastTrimLevel = level
        lastTrimAtMs = clock.nowMs()
        val activeId = _loadedModel.value?.modelId
        if (activeId != null) {
            val ev = LifecycleTransitionEvent(
                timestampMs = lastTrimAtMs ?: clock.nowMs(),
                from = _state.value,
                to = _state.value,
                modelId = activeId,
                reason = "OS onTrimMemory(level=$level); model kept resident (OS controls process lifetime).",
            )
            _lifecycleHistory.update { existing -> (existing + ev).takeLast(30) }
        }
    }

    fun setHeat(status: Int) = engine.setHeat(status)

    /** Measures the loaded model. Replies wait until it is done; [cancelGeneration] ends it early. */
    suspend fun measureSpeed(): List<CoreSpeed> = mutex.withLock {
        if (_loadedModel.value == null) emptyList() else withContext(dispatcher) { engine.measureSpeed() }
    }

    fun generateStream(
        systemPrompt: String,
        userPrompt: String,
        settings: GenerationSettings,
    ): Flow<GenerationEvent> = runSerializedStream(engine.generate(systemPrompt, userPrompt, settings))

    fun generateStreamMessages(
        turns: List<PromptTurn>,
        settings: GenerationSettings,
        chat: String? = null,
        quiet: Boolean = false, // for the app's own use, so the screen does not say that a reply is written
    ): Flow<GenerationEvent> = runSerializedStream(engine.generateMessages(turns, settings), chat, quiet)

    /**
     * Reads the chat up to the next message while nobody waits, so the reply to that message starts sooner. Nothing is
     * shown or stored. A reply that is asked for meanwhile waits for it, because it would have to read the same text.
     * Like a reply, it can be stopped as soon as this returns; the returned function does the work.
     */
    fun readAhead(turns: List<PromptTurn>, settings: GenerationSettings): suspend () -> Unit {
        val activeId = _loadedModel.value?.modelId ?: return {}
        val work = engine.readAhead(turns, settings)
        return {
            mutex.withLock {
                val activeModel = _loadedModel.value?.takeIf { it.modelId == activeId } ?: return@withLock
                withContext(dispatcher) {
                    work()
                    chats?.worked()
                    // Android may close the app at any time now, and only after this work does the chat begin as its next prompt will.
                    if (!appInForeground) chats?.putAway(stamp(activeModel))
                }
            }
        }
    }

    /** [source] is made by the caller, not here, because a reply can be stopped from the moment its stream exists. */
    private fun runSerializedStream(source: Flow<GenerationEvent>, chat: String? = null, quiet: Boolean = false): Flow<GenerationEvent> = flow {
        val activeId = _loadedModel.value?.modelId
        if (activeId == null) {
            emit(GenerationEvent.Failed(ElvynError.Validation("No model is loaded. Choose one in Library.")))
            return@flow
        }
        mutex.withLock {
            if (_loadedModel.value?.modelId != activeId) {
                emit(GenerationEvent.Failed(ElvynError.Validation("The model was switched before this reply could start. Send the message again.")))
                return@withLock
            }
            _loadedModel.value?.let { model -> if (chats != null) withContext(dispatcher) { chats.switchTo(chat, stamp(model)) } }
            try {
                // Only the producer runs on the native thread. It blocks inside JNI for the whole reply, so
                // collecting on the same single thread would deadlock once the channel buffer fills (AUD-001).
                source.flowOn(dispatcher).collect { event ->
                    if (!quiet) when (event) {
                        GenerationEvent.PrefillStarted ->
                            transitionTo(InferenceState.PREFILLING, activeId, "Prefilling prompt.")
                        is GenerationEvent.Token ->
                            transitionTo(InferenceState.GENERATING, activeId, "Decoding tokens.")
                        is GenerationEvent.Completed, is GenerationEvent.Cancelled ->
                            transitionTo(settledResidentState(), activeId, "Generation finished; model remains resident.")
                        is GenerationEvent.Failed -> {
                            _lastError.value = event.error
                            val target = if (_loadedModel.value != null) settledResidentState() else InferenceState.ERROR
                            transitionTo(target, activeId, "Generation failed: ${event.error.message}")
                        }
                    }
                    emit(event)
                }
            } catch (ce: CancellationException) {
                // The engine has already stopped this one reply. A general stop here could reach the next one too.
                if (_loadedModel.value != null) {
                    transitionTo(settledResidentState(), activeId, "Generation cancelled; model remains resident.")
                }
                throw ce
            } finally {
                chats?.worked()
            }
        }
    }

    private companion object {
        /** The app itself and a chat's own memory, roughly. */
        const val APP_BYTES = 450L * 1024 * 1024
    }

    fun close() {
        engine.cancelGeneration()
        nativeExecutor.shutdown()
    }

    private fun safePid(): Int = try {
        android.os.Process.myPid()
    } catch (_: Throwable) {
        0 // pure JVM unit tests
    }
}
