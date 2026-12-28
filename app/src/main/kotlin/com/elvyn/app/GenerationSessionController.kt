package com.elvyn.app

import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.Clock
import com.elvyn.core.common.DocumentCitation
import com.elvyn.core.common.ElvynError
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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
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
    /** How the reply ended, or null while it is written. */
    val endedAs: MessageStatus? = null,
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

    /** The prompt that is being read ahead. Its last message is still open. */
    @Volatile
    private var readingAhead: List<PromptTurn>? = null

    /** The job that [cancelAndAwait] waits for. It must not begin anything new. */
    @Volatile
    private var endingJob: Job? = null

    /** The turn that is being prepared or answered. Only one can exist, whoever asks and from whichever thread. */
    private val turnLock = Any()
    private val currentTurn = MutableStateFlow<TurnSlot?>(null)

    /** Whether a message is being prepared or answered. The model may still be loading for it. */
    val isBusy: Flow<Boolean> = currentTurn.map { it != null }.distinctUntilChanged()
    val isBusyNow: Boolean get() = currentTurn.value != null

    /** Permission to answer one message. Give it back with [releaseTurn] when no reply was started. */
    class TurnSlot internal constructor() {
        internal val started = AtomicBoolean(false)
    }

    /**
     * Claims the next reply before anything is saved. Null while another message is being prepared or answered, so a
     * double tap cannot store the message twice (AUD-011).
     */
    fun claimTurn(): TurnSlot? = TurnSlot().takeIf { currentTurn.compareAndSet(null, it) }

    /** Safe to call always: it does nothing once the reply has started, because the reply gives the slot back itself. */
    fun releaseTurn(slot: TurnSlot) {
        if (!slot.started.get()) currentTurn.compareAndSet(slot, null)
    }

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

    /**
     * The result arrives through [state]: the snapshot after this reply is not generating and holds its error, if any.
     * [nextTurns] turns the finished reply into the prompt of a next message whose text is still open, for a head start.
     */
    fun startGeneration(
        slot: TurnSlot,
        conversationId: String,
        projectId: String?,
        parentUserMessageId: String,
        modelId: String,
        turns: List<PromptTurn>,
        settings: GenerationSettings,
        citations: List<DocumentCitation>,
        memoryReceipts: List<PersistenceReceipt>,
        nextTurns: ((reply: String) -> List<PromptTurn>)? = null,
    ): ElvynResult<Unit> = synchronized(turnLock) {
        if (currentTurn.value !== slot || !slot.started.compareAndSet(false, true)) {
            return@synchronized ElvynResult.Err(ElvynError.Conflict("This reply was cancelled before it started."))
        }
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
        val placeholderInsert = save(placeholder, updateActiveLeaf = true)
        if (placeholderInsert is ElvynResult.Err) {
            currentTurn.compareAndSet(slot, null)
            return@synchronized ElvynResult.Err(ElvynError.DatabaseError("The reply could not be stored: ${placeholderInsert.error.message}"))
        }

        // Reading ahead helps only the message it was meant for. Any other prompt should not wait for it.
        if (readingAhead?.let { it.dropLast(1) != turns.dropLast(1) } == true) coordinator.cancelGeneration()

        // Made before the Stop button appears: Stop covers replies from the moment their stream exists.
        val stream = coordinator.generateStreamMessages(turns, settings, chat = conversationId)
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
                stream.collect { ev ->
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
                                save(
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
                                ev.finishReason == GenerationFinishReason.TIMEOUT ||
                                ev.finishReason == GenerationFinishReason.TOO_HOT
                            ) {
                                finalStatus = MessageStatus.INCOMPLETE
                                errorMsg = when (ev.finishReason) {
                                    GenerationFinishReason.CONTEXT_LIMIT -> "The reply stopped because this chat is full. Start a new chat to go on."
                                    GenerationFinishReason.TIMEOUT -> "The reply stopped because it took too long."
                                    GenerationFinishReason.TOO_HOT -> "The reply stopped because the phone is too hot. Let it cool down, then ask for the rest."
                                    else -> "The reply reached its longest length. Ask for the next part."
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
                content = finalAnswer.ifBlank { errorMsg ?: ChatTurnPlanner.CANCELLED_BEFORE_OUTPUT },
                thinkingContent = finalThinking,
                status = finalStatus,
                tokenStats = finalStats,
                generationDiagnostics = finalDiagnostics,
            )
            // The placeholder already made this reply the end of the chat. Doing it again would undo a branch picked meanwhile.
            val saved = save(finalMsg, updateActiveLeaf = false)
            if (saved is ElvynResult.Err) errorMsg = "The reply could not be saved: ${saved.error.message}"
            dirty.set(false)
            currentTurn.compareAndSet(slot, null)
            _state.value = ActiveGenerationSnapshot(
                isGenerating = false,
                conversationId = null,
                placeholderMessageId = null,
                modelId = null,
                streamingAnswer = "",
                streamingThinking = "",
                errorMessage = errorMsg,
                endedAs = finalStatus,
                revision = clock.nowMs(),
            )
            if (nextTurns != null && finalStatus != MessageStatus.ERROR && finalAnswer.isNotBlank()) {
                try {
                    val next = nextTurns(finalAnswer)
                    val work = synchronized(turnLock) {
                        // A message that is already on its way will read this text itself.
                        if (currentTurn.value != null || endingJob === coroutineContext[Job]) return@launch
                        readingAhead = next
                        coordinator.readAhead(next, settings)
                    }
                    work()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Only a head start: the next message is then read in full.
                } finally {
                    readingAhead = null
                }
            }
        }
        ElvynResult.Ok(Unit)
    }

    /** A failed write must not leave the chat stuck in "generating". */
    private fun save(message: ChatMessage, updateActiveLeaf: Boolean): ElvynResult<*> = try {
        store.save(message, updateActiveLeaf)
    } catch (e: Exception) {
        ElvynResult.Err(ElvynError.DatabaseError(e.message ?: "Database write failed.", e))
    }

    fun cancelGeneration() {
        coordinator.cancelGeneration()
    }

    /** Also takes back a message that is still waiting for its model, which [cancelGeneration] does not. */
    fun stopTurn() {
        synchronized(turnLock) { currentTurn.value?.let(::releaseTurn) }
        coordinator.cancelGeneration()
    }

    /** Returns when no message is being prepared or answered. Null when it got no reply at all. */
    suspend fun awaitEndOfTurn(): ActiveGenerationSnapshot? {
        val before = state.value
        isBusy.first { !it }
        val after = state.first { !it.isGenerating }
        return after.takeIf { it !== before }
    }

    /**
     * Cancels active generation and waits for the DB finalization coroutine to exit before
     * callers close SQLCipher or checkpoint WAL (prevents post-close database writes).
     */
    suspend fun cancelAndAwait() {
        // A message that is still being prepared loses its claim, so it cannot start a reply after this returns.
        synchronized(turnLock) {
            currentTurn.value?.let(::releaseTurn)
            endingJob = activeJob
        }
        coordinator.cancelGeneration()
        val job = activeJob
        if (job != null && job.isActive) {
            job.join()
        }
    }
}
