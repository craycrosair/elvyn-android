package com.elvyn.core.inference

import android.os.Build
import com.elvyn.core.common.Clock
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationDiagnostics
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.HardwareTopologySnapshot
import com.elvyn.core.common.ModelResidencyRecord
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.TokenStats
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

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
    ): Int
    external fun nativeRequestCancel()
    external fun nativeGenerate(
        systemPrompt: String,
        userPrompt: String,
        maxNewTokens: Int,
        timeoutMillis: Long,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        seed: Int,
        enableThinking: Boolean,
        enablePrefixCache: Boolean,
        callback: NativeTokenCallback,
    ): Int
    external fun nativeGenerateMessages(
        roles: Array<String>,
        contents: Array<String>,
        maxNewTokens: Int,
        timeoutMillis: Long,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        seed: Int,
        enableThinking: Boolean,
        enablePrefixCache: Boolean,
        callback: NativeTokenCallback,
    ): Int
    external fun nativeGetLastMetricsJson(): String
    external fun nativeUnload()
    external fun nativeShutdown()
}

/**
 * Real llama.cpp v1.2.0 CPU inference engine backed by libelvyn_llama.so (ARM64 KleidiAI or x86_64 SSE4.2).
 * Native library loading is deferred via lazy initialization so cold startup never stalls the first UI frame.
 * Native pointers never leave C++.
 */
class LlamaCppEngine : InferenceEngine {
    @Volatile
    private var backendInited = false

    private fun ensureNativeInit(): Boolean {
        if (!LlamaNativeBridge.loaded) return false
        if (!backendInited) {
            synchronized(this) {
                if (!backendInited) {
                    LlamaNativeBridge.nativeInit()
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
        )
        if (rc != 0) {
            return ElvynResult.Err(mapNativeError(rc))
        }
        val nativeConfirmed = LlamaNativeBridge.nativeIsModelLoaded()
        if (!nativeConfirmed) {
            return ElvynResult.Err(ElvynError.NativeError(-3, "Native load returned OK, but native runtime reports no active model."))
        }
        val metrics = parseMetrics(LlamaNativeBridge.nativeGetLastMetricsJson())
        val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: System.getProperty("os.arch") ?: "unknown"
        val sysInfo = LlamaNativeBridge.nativeSystemInfo()
        val backendDesc = when {
            sysInfo.contains("KLEIDIAI", ignoreCase = true) || abi == "arm64-v8a" ->
                "llama.cpp ($abi / CPU + KleidiAI)"
            abi == "x86_64" -> "llama.cpp (x86_64 CPU SSE4.2)"
            else -> "llama.cpp ($abi CPU)"
        }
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
            ),
        )
    }

    override suspend fun unloadModel() {
        if (backendInited && LlamaNativeBridge.loaded) {
            LlamaNativeBridge.nativeUnload()
        }
    }

    override fun cancelGeneration() {
        if (backendInited && LlamaNativeBridge.loaded) {
            LlamaNativeBridge.nativeRequestCancel()
        }
    }

    override fun generate(
        systemPrompt: String,
        userPrompt: String,
        settings: GenerationSettings,
    ): Flow<GenerationEvent> = runNativeGenerate(settings) { callback ->
        LlamaNativeBridge.nativeGenerate(
            systemPrompt = systemPrompt,
            userPrompt = userPrompt,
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
    }

    override fun generateMessages(
        turns: List<PromptTurn>,
        settings: GenerationSettings,
    ): Flow<GenerationEvent> = runNativeGenerate(settings) { callback ->
        val roles = Array(turns.size) { turns[it].role }
        val contents = Array(turns.size) { turns[it].content }
        LlamaNativeBridge.nativeGenerateMessages(
            roles = roles,
            contents = contents,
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
    }

    private fun runNativeGenerate(
        settings: GenerationSettings,
        invokeNative: (NativeTokenCallback) -> Int,
    ): Flow<GenerationEvent> = callbackFlow {
        if (!ensureNativeInit()) {
            trySend(GenerationEvent.Failed(ElvynError.NativeError(-1, "Native inference library is not loaded on this ABI.")))
            close()
            return@callbackFlow
        }

        val cancelled = AtomicBoolean(false)
        val rawBuffer = StringBuilder()
        val splitter = ThinkingStreamSplitter()
        val stopFilter = StopSequenceFilter(settings.stopSequences)
        trySend(GenerationEvent.PrefillStarted).getOrThrow()

        val rc = invokeNative(
            object : NativeTokenCallback {
                override fun onToken(piece: String): Boolean {
                    if (cancelled.get()) return false
                    val filtered = stopFilter.push(piece)
                    rawBuffer.append(filtered.text)
                    for (chunk in splitter.push(filtered.text)) {
                        trySendBlocking(GenerationEvent.Token(chunk.text, chunk.isThinking)).getOrThrow()
                    }
                    return !cancelled.get() && !filtered.stopped
                }
            },
        )

        val finalFilteredTail = stopFilter.finish()
        rawBuffer.append(finalFilteredTail)
        for (chunk in splitter.push(finalFilteredTail)) {
            trySendBlocking(GenerationEvent.Token(chunk.text, chunk.isThinking)).getOrThrow()
        }
        for (tail in splitter.flush()) {
            trySendBlocking(GenerationEvent.Token(tail.text, tail.isThinking)).getOrThrow()
        }
        val metrics = parseMetrics(LlamaNativeBridge.nativeGetLastMetricsJson())
        val stats = metrics.stats
        val diagnostics = GenerationDiagnostics(
            requestedOutputBudget = settings.maxNewTokens,
            effectiveOutputBudget = metrics.effectiveOutputBudget.takeIf { it > 0 } ?: settings.maxNewTokens,
            promptTokenCount = stats.promptTokens,
            availableContext = metrics.availableContext,
            actualGeneratedTokenCount = stats.decodeTokens,
            finishReason = GenerationFinishReason.MODEL_END_TOKEN,
            budgetReductionReason = if (metrics.effectiveOutputBudget in 1 until settings.maxNewTokens) {
                "Reduced to remaining context capacity (${metrics.availableContext} tokens available)."
            } else null,
        )
        val (answer, thinking) = ThinkingTagParser.split(rawBuffer.toString())

        when (rc) {
            0 -> trySend(GenerationEvent.Completed(answer, thinking, stats, GenerationFinishReason.MODEL_END_TOKEN, diagnostics.copy(finishReason = GenerationFinishReason.MODEL_END_TOKEN))).getOrThrow()
            5 -> if (stopFilter.stopped) {
                trySend(GenerationEvent.Completed(answer, thinking, stats, GenerationFinishReason.STOP_SEQUENCE, diagnostics.copy(finishReason = GenerationFinishReason.STOP_SEQUENCE))).getOrThrow()
            } else trySend(GenerationEvent.Cancelled(answer, stats, diagnostics = diagnostics.copy(finishReason = GenerationFinishReason.CANCELLED)))
            8 -> trySend(GenerationEvent.Completed(answer, thinking, stats, GenerationFinishReason.MAX_OUTPUT_TOKENS, diagnostics.copy(finishReason = GenerationFinishReason.MAX_OUTPUT_TOKENS))).getOrThrow()
            9, 4 -> trySend(GenerationEvent.Completed(answer, thinking, stats, GenerationFinishReason.CONTEXT_LIMIT, diagnostics.copy(finishReason = GenerationFinishReason.CONTEXT_LIMIT))).getOrThrow()
            10 -> trySend(GenerationEvent.Failed(ElvynError.NativeError(rc, "Output contained malformed trailing UTF-8; U+FFFD was emitted. ${LlamaNativeBridge.nativeGetLastErrorMessage()}"), diagnostics = diagnostics.copy(finishReason = GenerationFinishReason.NATIVE_ERROR)))
            11 -> trySend(GenerationEvent.Completed(answer, thinking, stats, GenerationFinishReason.TIMEOUT, diagnostics.copy(finishReason = GenerationFinishReason.TIMEOUT))).getOrThrow()
            else -> trySend(GenerationEvent.Failed(mapNativeError(rc), diagnostics = diagnostics.copy(finishReason = GenerationFinishReason.NATIVE_ERROR)))
        }
        close()

        awaitClose {
            cancelled.set(true)
            LlamaNativeBridge.nativeRequestCancel()
        }
    }.buffer(Channel.BUFFERED)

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

    private fun mapNativeError(rc: Int): ElvynError {
        val detail = LlamaNativeBridge.nativeGetLastErrorMessage().takeIf { it.isNotBlank() }
        val suffix = if (detail != null) " ($detail)" else ""
        return when (rc) {
            1 -> ElvynError.Validation("No model is currently loaded.$suffix")
            2 -> ElvynError.CorruptModel("llama.cpp failed to load the GGUF model file.$suffix")
            3 -> ElvynError.OutOfMemory("Failed to allocate llama.cpp inference context. Try a smaller context length or Efficiency profile.$suffix")
            4 -> ElvynError.ContextOverflow(0, 0)
            5 -> ElvynError.Cancelled()
            6 -> ElvynError.NativeError(rc, "Native token decode failed.$suffix")
            else -> ElvynError.NativeError(rc, "Native runtime error code $rc.$suffix")
        }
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
    private val onResidencyChanged: ((ModelResidencyRecord) -> Unit)? = null,
) {
    private val nativeExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "elvyn-native-inference").apply { isDaemon = true }
    }
    private val dispatcher = nativeExecutor.asCoroutineDispatcher()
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

                // Unload existing model strictly BEFORE loading next model to avoid double-peak RAM.
                if (_loadedModel.value != null) {
                    engine.unloadModel()
                    _loadedModel.value = null
                }
                val result = engine.loadModelConfigured(modelId, filePath, cfg)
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
                            lastTransitionMs = clock.nowMs(),
                            lastReason = "Loaded resident in process memory.",
                        ),
                    )
                } else if (result is ElvynResult.Err) {
                    _lastError.value = result.error
                    transitionTo(InferenceState.ERROR, modelId, "Load failed: ${result.error.message}")
                    onResidencyChanged?.invoke(
                        ModelResidencyRecord(
                            modelId = null,
                            cleanUnload = true,
                            pid = safePid(),
                            processInstanceId = processInstanceId,
                            lastTransitionMs = clock.nowMs(),
                            lastReason = "Load failed cleanly.",
                        ),
                    )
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
                    true
                }
            }
        }
    }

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

    fun generateStream(
        systemPrompt: String,
        userPrompt: String,
        settings: GenerationSettings,
    ): Flow<GenerationEvent> = runSerializedStream(settings) {
        engine.generate(systemPrompt, userPrompt, settings)
    }

    fun generateStreamMessages(
        turns: List<PromptTurn>,
        settings: GenerationSettings,
    ): Flow<GenerationEvent> = runSerializedStream(settings) {
        engine.generateMessages(turns, settings)
    }

    private fun runSerializedStream(
        settings: GenerationSettings,
        source: () -> Flow<GenerationEvent>,
    ): Flow<GenerationEvent> = flow {
        val activeId = _loadedModel.value?.modelId
        if (activeId == null) {
            emit(GenerationEvent.Failed(ElvynError.Validation("No model loaded. Import or select a GGUF model in Library.")))
            return@flow
        }
        mutex.withLock {
            try {
                // Only the producer runs on the native thread. It blocks inside JNI for the whole reply, so
                // collecting on the same single thread would deadlock once the channel buffer fills (AUD-001).
                source().flowOn(dispatcher).collect { event ->
                    when (event) {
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
                engine.cancelGeneration()
                if (_loadedModel.value != null) {
                    transitionTo(settledResidentState(), activeId, "Generation cancelled; model remains resident.")
                }
                throw ce
            }
        }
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
