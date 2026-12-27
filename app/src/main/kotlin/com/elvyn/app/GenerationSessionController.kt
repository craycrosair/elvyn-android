package com.elvyn.app

import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.Clock
import com.elvyn.core.common.DocumentCitation
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationDiagnostics
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.IdGenerator
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.PersistenceReceipt
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TokenStats
import com.elvyn.core.inference.GenerationEvent
import com.elvyn.core.inference.InferenceCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

data class ActiveGenerationSnapshot(
    val isGenerating: Boolean = false,
    val conversationId: String? = null,
    val placeholderMessageId: String? = null,
    val modelId: String? = null,
    val streamingAnswer: String = "",
    val streamingThinking: String = "",
    val errorMessage: String? = null,
    val revision: Long = 0L,
)

/** Where replies are written. Implemented by the database repository. */
fun interface ReplyStore {
    fun save(message: ChatMessage, updateActiveLeaf: Boolean): ElvynResult<*>
}

/**
 * Process-scoped streaming generation controller owned by ElvynContainer (NOT ViewModel).
 *
 * Guarantees:
 * - Screen navigation, backgrounding, or Activity recreation never cancels active generation.
 * - Immediately inserts a STREAMING placeholder row in SQLCipher and checkpoints periodically
 *   so sudden process death leaves recoverable partial content marked INCOMPLETE on next launch.
 * - Exposes raw live buffers that UI drains once per display frame (withFrameNanos) for zero-lag
 *   rendering across 60 / 90 / 120 Hz screens without spamming Compose state per token.
 */
class GenerationSessionController(
    private val appScope: CoroutineScope,
    private val coordinator: InferenceCoordinator,
    private val store: ReplyStore,
    private val clock: Clock,
    private val ids: IdGenerator,
) {
    private val bufLock = Any()
    private val ansBuf = StringBuilder()
    private val thinkBuf = StringBuilder()
    private val dirty = AtomicBoolean(false)

    private val _state = MutableStateFlow(ActiveGenerationSnapshot())
    val state: StateFlow<ActiveGenerationSnapshot> = _state.asStateFlow()

    @Volatile
    private var activeJob: Job? = null

    fun hasDirtyFrame(): Boolean = dirty.get()

    /** Returns current accumulated live text without mutating the dirty flag (for re-attaching UI). */
    fun peekLiveText(): Pair<String, String> = synchronized(bufLock) {
        ansBuf.toString() to thinkBuf.toString()
    }

    /**
     * Reads the latest accumulated answer/thinking text strictly when dirty (called once per vsync frame).
     */
    fun drainLiveText(): Pair<String, String> {
        dirty.set(false)
        synchronized(bufLock) {
            return ansBuf.toString() to thinkBuf.toString()
        }
    }

    fun startGeneration(
        conversationId: String,
        projectId: String?,
        parentUserMessageId: String,
        modelId: String,
        turns: List<PromptTurn>,
        settings: GenerationSettings,
        citations: List<DocumentCitation>,
        memoryReceipts: List<PersistenceReceipt>,
        onFinished: (conversationId: String, errorBanner: String?) -> Unit,
    ): Boolean {
        if (activeJob?.isActive == true) return false
        val placeholderId = ids.newId("msg")
        val startedAt = clock.nowMs()

        synchronized(bufLock) {
            ansBuf.setLength(0)
            thinkBuf.setLength(0)
        }
        dirty.set(false)

        val placeholder = ChatMessage(
            id = placeholderId,
            conversationId = conversationId,
            projectId = projectId,
            parentMessageId = parentUserMessageId,
            role = MessageRole.ASSISTANT,
            content = "",
            modelId = modelId,
            status = MessageStatus.STREAMING,
            citations = citations,
            memoryReceipts = memoryReceipts,
            createdAtMs = startedAt,
        )
        val placeholderInsert = store.save(placeholder, updateActiveLeaf = true)
        if (placeholderInsert is ElvynResult.Err) {
            onFinished(conversationId, "Failed to persist reply placeholder: ${placeholderInsert.error.message}")
            return false
        }

        _state.value = ActiveGenerationSnapshot(
            isGenerating = true,
            conversationId = conversationId,
            placeholderMessageId = placeholderId,
            modelId = modelId,
            streamingAnswer = "",
            streamingThinking = "",
            errorMessage = null,
            revision = startedAt,
        )

        activeJob = appScope.launch {
            var finalStatus = MessageStatus.COMPLETE
            var finalStats: TokenStats? = null
            var finalDiagnostics: GenerationDiagnostics? = null
            var errorMsg: String? = null
            var lastDbCheckpointMs = startedAt
            var dirtySinceCheckpoint = false
            val checkpointIntervalMs = 1_500L

            try {
                coordinator.generateStreamMessages(
                    turns = turns,
                    settings = settings,
                ).collect { ev ->
                    when (ev) {
                        GenerationEvent.PrefillStarted -> Unit
                        is GenerationEvent.Token -> {
                            synchronized(bufLock) {
                                if (ev.isThinking) thinkBuf.append(ev.text) else ansBuf.append(ev.text)
                            }
                            dirty.set(true)
                            dirtySinceCheckpoint = true
                            val nowMs = clock.nowMs()
                            if (dirtySinceCheckpoint && nowMs - lastDbCheckpointMs >= checkpointIntervalMs) {
                                lastDbCheckpointMs = nowMs
                                dirtySinceCheckpoint = false
                                val (aSnap, tSnap) = synchronized(bufLock) {
                                    ansBuf.toString() to thinkBuf.toString().takeIf { it.isNotBlank() }
                                }
                                store.save(
                                    placeholder.copy(
                                        content = aSnap,
                                        thinkingContent = tSnap,
                                        status = MessageStatus.STREAMING,
                                    ),
                                    updateActiveLeaf = false,
                                )
                            }
                        }
                        is GenerationEvent.Completed -> {
                            finalStats = ev.stats
                            finalDiagnostics = ev.diagnostics
                            if (ev.finishReason == GenerationFinishReason.MAX_OUTPUT_TOKENS ||
                                ev.finishReason == GenerationFinishReason.CONTEXT_LIMIT ||
                                ev.finishReason == GenerationFinishReason.TIMEOUT
                            ) {
                                finalStatus = MessageStatus.INCOMPLETE
                                errorMsg = when (ev.finishReason) {
                                    GenerationFinishReason.CONTEXT_LIMIT -> "Response incomplete: context limit reached."
                                    GenerationFinishReason.TIMEOUT -> "Response incomplete: generation timed out."
                                    else -> "Response incomplete: output token limit reached. Continue by asking for the next part."
                                }
                            }
                            synchronized(bufLock) {
                                ansBuf.setLength(0)
                                ansBuf.append(ev.fullText)
                                thinkBuf.setLength(0)
                                ev.thinkingText?.let(thinkBuf::append)
                            }
                            dirty.set(true)
                        }
                        is GenerationEvent.Cancelled -> {
                            finalStatus = MessageStatus.CANCELLED
                            finalStats = ev.stats
                            finalDiagnostics = ev.diagnostics
                        }
                        is GenerationEvent.Failed -> {
                            finalStatus = MessageStatus.ERROR
                            errorMsg = ev.error.message
                            finalDiagnostics = ev.diagnostics
                        }
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                finalStatus = MessageStatus.CANCELLED
            } catch (e: Exception) {
                finalStatus = MessageStatus.ERROR
                errorMsg = e.message ?: "Unexpected generation error."
            }

            val (finalAnswer, finalThinking) = synchronized(bufLock) {
                ansBuf.toString() to thinkBuf.toString().takeIf { it.isNotBlank() }
            }
            if (finalAnswer.isBlank()) {
                // Kept out of later prompts: only complete and incomplete replies count as part of the chat.
                if (finalStatus == MessageStatus.COMPLETE) {
                    errorMsg = "The model returned an empty reply. Tap Regenerate to try again."
                } else if (finalStatus == MessageStatus.INCOMPLETE && finalThinking != null) {
                    errorMsg = "The reply reached its limit while the model was still thinking. Raise the output limit in Settings or tap Regenerate."
                }
                if (finalStatus != MessageStatus.CANCELLED) finalStatus = MessageStatus.ERROR
            }
            val finalMsg = placeholder.copy(
                content = finalAnswer.ifBlank { errorMsg ?: "(cancelled before output)" },
                thinkingContent = finalThinking,
                status = finalStatus,
                tokenStats = finalStats,
                generationDiagnostics = finalDiagnostics,
            )
            // The placeholder already made this reply the end of the chat. Doing it again would undo a branch picked meanwhile.
            val saved = store.save(finalMsg, updateActiveLeaf = false)
            if (saved is ElvynResult.Err) errorMsg = "The reply could not be saved: ${saved.error.message}"
            dirty.set(false)
            _state.value = ActiveGenerationSnapshot(
                isGenerating = false,
                conversationId = null,
                placeholderMessageId = null,
                modelId = null,
                streamingAnswer = "",
                streamingThinking = "",
                errorMessage = errorMsg,
                revision = clock.nowMs(),
            )
            onFinished(conversationId, errorMsg)
        }
        return true
    }

    fun cancelGeneration() {
        coordinator.cancelGeneration()
    }

    /**
     * Cancels active generation and waits for the DB finalization coroutine to exit before
     * callers close SQLCipher or checkpoint WAL (prevents post-close database writes).
     */
    suspend fun cancelAndAwait() {
        coordinator.cancelGeneration()
        val job = activeJob
        if (job != null && job.isActive) {
            job.join()
        }
    }
}
