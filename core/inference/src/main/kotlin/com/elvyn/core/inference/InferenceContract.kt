package com.elvyn.core.inference

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationDiagnostics
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.HardwareTopologySnapshot
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TokenStats
import kotlinx.coroutines.flow.Flow

/**
 * Authoritative model residency and lifecycle state machine.
 * Transitions reflect confirmed native memory state rather than optimistic UI flags.
 */
enum class InferenceState {
    UNLOADED,
    LOADING,
    READY_RESIDENT,
    BACKGROUND_RESIDENT,
    PREFILLING,
    GENERATING,
    UNLOADING,
    EVICTED_BY_SYSTEM,
    RESTORING,
    ERROR,
}

data class EngineLoadConfig(
    val contextLength: Int = 4096,
    val threads: Int = 0,
    val useMmap: Boolean = true,
    val batchSize: Int = 256,
    val ubatchSize: Int = 128,
    val quantizeKvCache: Boolean = true,
    val flashAttentionMode: Int = -1, // -1 AUTO, 0 DISABLED, 1 ENABLED
    val performanceProfile: PerformanceProfile = PerformanceProfile.BALANCED,
    val enablePrefixCache: Boolean = true,
    /** Copies the weights into a faster layout. The copy cannot leave memory again; see `ModelFit`. */
    val copyWeights: Boolean = true,
    /** The part of the file that is read from storage word by word; see `GgufMetadata.fromStorageBytes`. */
    val fromStorageBytes: Long = 0L,
    /** When there is no memory for [contextLength], the engine tries half of it, and again, but not less than this. */
    val leastContextLength: Int = contextLength,
) {
    companion object {
        fun fromSettings(settings: GenerationSettings): EngineLoadConfig {
            val p = settings.performanceProfile
            return EngineLoadConfig(
                contextLength = settings.contextLength,
                threads = settings.threads,
                useMmap = true,
                batchSize = p.batchSize,
                ubatchSize = p.ubatchSize,
                quantizeKvCache = p.quantizeKvCache,
                flashAttentionMode = -1,
                performanceProfile = p,
                enablePrefixCache = settings.enablePrefixCache,
            )
        }
    }
}

data class LoadedModelRuntimeInfo(
    val modelId: String,
    val modelPath: String,
    val contextLength: Int,
    val threads: Int,
    val loadTimeMs: Long,
    val rssMbAfterLoad: Long,
    val backendDescription: String,
    val performanceProfile: PerformanceProfile = PerformanceProfile.BALANCED,
    val kvCacheType: String = "F16",
    val flashAttentionEnabled: Boolean = false,
    val batchSize: Int = 256,
    val ubatchSize: Int = 128,
    val useMmap: Boolean = true,
    val prefixCacheEnabled: Boolean = true,
    val nativeVerifiedLoaded: Boolean = false,
    val copiedWeights: Boolean = false,
    /** What the model's weights hold in memory. */
    val memoryBytes: Long = 0L,
)

data class LifecycleTransitionEvent(
    val timestampMs: Long,
    val from: InferenceState,
    val to: InferenceState,
    val modelId: String?,
    val reason: String,
)

sealed interface GenerationEvent {
    data object PrefillStarted : GenerationEvent
    data class Token(val text: String, val isThinking: Boolean = false) : GenerationEvent
    data class Completed(
        val fullText: String,
        val thinkingText: String?,
        val stats: TokenStats,
        val finishReason: GenerationFinishReason = GenerationFinishReason.MODEL_END_TOKEN,
        val diagnostics: GenerationDiagnostics? = null,
    ) : GenerationEvent
    data class Cancelled(
        val partialText: String,
        val stats: TokenStats,
        val finishReason: GenerationFinishReason = GenerationFinishReason.CANCELLED,
        val diagnostics: GenerationDiagnostics? = null,
    ) : GenerationEvent
    data class Failed(
        val error: ElvynError,
        val finishReason: GenerationFinishReason = GenerationFinishReason.NATIVE_ERROR,
        val diagnostics: GenerationDiagnostics? = null,
    ) : GenerationEvent
}

interface InferenceEngine {
    fun isNativeAvailable(): Boolean
    fun isModelLoaded(): Boolean = false
    fun systemInfo(): String
    fun hardwareTopology(): HardwareTopologySnapshot? = null
    fun currentRssMb(): Long
    fun peakRssMb(): Long
    fun inspectGgufJson(filePath: String): ElvynResult<String>
    suspend fun loadModel(
        modelId: String,
        filePath: String,
        contextLength: Int,
        threads: Int,
    ): ElvynResult<LoadedModelRuntimeInfo>
    suspend fun loadModelConfigured(
        modelId: String,
        filePath: String,
        config: EngineLoadConfig,
    ): ElvynResult<LoadedModelRuntimeInfo> = loadModel(modelId, filePath, config.contextLength, config.threads)
    suspend fun unloadModel()
    fun cancelGeneration()

    /** How warm the phone is, as in Android's PowerManager. A running reply slows down or ends when it gets too hot. */
    fun setHeat(status: Int) = Unit

    /** Measures the loaded model on each choice of cores. Blocks, belongs on the native thread, stopped by [cancelGeneration]. */
    fun measureSpeed(): List<CoreSpeed> = emptyList()
    fun generate(
        systemPrompt: String,
        userPrompt: String,
        settings: GenerationSettings,
    ): Flow<GenerationEvent>
    /**
     * Returns the work of reading [turns] up to the text of the last one, which is not written yet, so that the reply
     * to it can start sooner. The work blocks, belongs on the native thread, and is stopped by [cancelGeneration] from now on.
     */
    fun readAhead(turns: List<PromptTurn>, settings: GenerationSettings): () -> Unit = {}

    /** What the model has read, if it is at least [leastTokens] long and fits into [mostBytes]. It holds the chat's text. */
    fun packChat(leastTokens: Int, mostBytes: Long): NativeBytes? = null
    fun allocate(bytes: Long): NativeBytes? = null

    /** Puts back what [packChat] gave. When it does not fit the loaded model, the model has read nothing afterwards. */
    fun unpackChat(bytes: NativeBytes): Boolean = false

    fun generateMessages(
        turns: List<PromptTurn>,
        settings: GenerationSettings,
    ): Flow<GenerationEvent> {
        val sys = turns.filter { it.role.equals("system", ignoreCase = true) }.joinToString("\n\n") { it.content }
        val nonSys = turns.filterNot { it.role.equals("system", ignoreCase = true) }
        val userPrompt = if (nonSys.size == 1 && nonSys[0].role.equals("user", ignoreCase = true)) {
            nonSys[0].content
        } else {
            nonSys.joinToString("\n\n") { "${it.role.uppercase()}: ${it.content}" }
        }
        return generate(sys, userPrompt, settings)
    }
}
