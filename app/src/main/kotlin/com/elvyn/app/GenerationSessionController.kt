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
import com.elvyn.core.common.MessageAttachment
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.PersistenceReceipt
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TokenStats
import com.elvyn.core.inference.GenerationEvent
import com.elvyn.core.inference.InferenceCoordinator
import com.elvyn.core.models.ModelCatalog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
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
    /** Set while the reply is a picture that is being made. */
    val picture: PictureProgress? = null,
)

/** Where replies are written. Implemented by the database repository. */
fun interface ReplyStore {
    fun save(message: ChatMessage, updateActiveLeaf: Boolean): ElvynResult<*>

    /** For a reply that is a picture. Both are stored, or nothing. */
    fun savePicture(message: ChatMessage, id: String, jpeg: ByteArray): ElvynResult<*> = ElvynResult.Err(ElvynError.Validation("No pictures here."))
}

/** What a reply may need beyond its first prompt. All prompts are for the same question. */
interface ReplyPlan {
    /** For the rest of a reply that has [written] so far. When the last prompt left no more room, it is [full] and has to be shorter. */
    fun goOn(written: String, full: Boolean): List<PromptTurn>

    /** For a prompt that turned out to be [tokens] long, which is more than the model holds. */
    fun smaller(tokens: Int): List<PromptTurn>

    /** The prompt of a next message whose text is still open, for a head start. Null when that is not worth the battery. */
    fun next(reply: String): List<PromptTurn>?

    /** Asks the model for a summary while it still sees the whole chat. Null as long as none is needed. */
    fun summaryAsk(reply: String): List<PromptTurn>?
    fun keepSummary(text: String)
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

    /** Set by every Stop, because a reply can be between two of its parts. */
    @Volatile
    private var stopAsked = false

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

    /** False once the message was taken back with [stopTurn] before its reply started. */
    fun isClaimed(slot: TurnSlot): Boolean = currentTurn.value === slot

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
     * With a [plan], a reply that fills the model's memory goes on in the same message until it is finished or has
     * [settings]' `maxNewTokens`. [begun] is a stored reply of the same question to go on with, instead of a new one.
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
        plan: ReplyPlan? = null,
        begun: ChatMessage? = null,
    ): ElvynResult<Unit> = synchronized(turnLock) {
        if (currentTurn.value !== slot || !slot.started.compareAndSet(false, true)) {
            return@synchronized ElvynResult.Err(ElvynError.Conflict(say(R.string.this_reply_was_cancelled_before_it_started)))
        }
        val placeholderId = begun?.id ?: ids.newId("msg")
        val startedAt = clock.nowMs()

        showText(begun?.content.orEmpty(), begun?.thinkingContent)
        dirty.set(false)
        stopAsked = false

        val placeholder = begun?.copy(modelId = modelId, status = MessageStatus.STREAMING) ?: ChatMessage(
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
        val placeholderInsert = save(placeholder, updateActiveLeaf = begun == null)
        if (placeholderInsert is ElvynResult.Err) {
            currentTurn.compareAndSet(slot, null)
            return@synchronized ElvynResult.Err(ElvynError.DatabaseError(say(R.string.the_reply_could_not_be_stored, placeholderInsert.error.message)))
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
            var finalStats: TokenStats? = begun?.tokenStats
            var finalDiagnostics: GenerationDiagnostics? = null
            var errorMsg: String? = null
            var lastDbCheckpointMs = startedAt
            val checkpointIntervalMs = 1_500L

            fun checkpoint() {
                val nowMs = clock.nowMs()
                if (nowMs - lastDbCheckpointMs < checkpointIntervalMs) return
                lastDbCheckpointMs = nowMs
                val (answer, thinking) = peekLiveText()
                save(placeholder.copy(content = answer, thinkingContent = thinking.ifBlank { null }, status = MessageStatus.STREAMING), updateActiveLeaf = false)
            }

            try {
                val goes = ReplyGoes(plan, settings)
                var part: Pair<Flow<GenerationEvent>, GenerationSettings>? = stream to settings
                while (part != null) {
                    val (answerBefore, thinkingBefore) = peekLiveText()
                    var end: GenerationEvent? = null
                    part.first.collect { ev ->
                        when (ev) {
                            GenerationEvent.PrefillStarted -> Unit
                            is GenerationEvent.Token -> {
                                synchronized(bufLock) { (if (ev.isThinking) thinkBuf else ansBuf).append(ev.text) }
                                dirty.set(true)
                                checkpoint()
                            }
                            else -> end = ev
                        }
                    }
                    when (val ev = end) {
                        is GenerationEvent.Completed -> {
                            finalStats = (finalStats ?: TokenStats()) + ev.stats
                            finalDiagnostics = ev.diagnostics
                            // The engine has taken the tags out properly, but also the space that joins this part to the one before.
                            val space = peekLiveText().first.drop(answerBefore.length).takeWhile(Char::isWhitespace)
                            showText(
                                if (answerBefore.isBlank()) ev.fullText else answerBefore + space + ev.fullText,
                                listOfNotNull(thinkingBefore.ifBlank { null }, ev.thinkingText).joinToString("\n").ifBlank { null },
                            )
                            errorMsg = when (ev.finishReason) {
                                GenerationFinishReason.CONTEXT_LIMIT -> say(R.string.the_reply_stopped_because_this_chat_is)
                                GenerationFinishReason.TIMEOUT -> say(R.string.the_reply_stopped_because_it_took_too)
                                GenerationFinishReason.TOO_HOT -> say(R.string.the_reply_stopped_because_the_phone_is)
                                GenerationFinishReason.MAX_OUTPUT_TOKENS -> say(R.string.the_reply_reached_its_longest_length_ask)
                                else -> null
                            }
                            finalStatus = if (errorMsg != null || ev.finishReason == GenerationFinishReason.REPEATING) MessageStatus.INCOMPLETE else MessageStatus.COMPLETE
                        }
                        is GenerationEvent.Cancelled -> {
                            finalStatus = MessageStatus.CANCELLED
                            errorMsg = null
                            finalStats = (finalStats ?: TokenStats()) + ev.stats
                            finalDiagnostics = ev.diagnostics
                        }
                        is GenerationEvent.Failed -> {
                            // What earlier parts wrote stays a part of the chat.
                            finalStatus = if (answerBefore.isBlank()) MessageStatus.ERROR else MessageStatus.INCOMPLETE
                            errorMsg = ev.error.message
                            finalDiagnostics = ev.diagnostics
                        }
                        else -> Unit
                    }
                    val (answer, thinking) = peekLiveText()
                    part = if (coordinator.loadedModel.value?.modelId != modelId) null else goes.after(end, answer, thinking)?.let { (nextTurns, nextSettings) ->
                        val next = coordinator.generateStreamMessages(nextTurns, nextSettings, chat = conversationId)
                        // A Stop from between the two parts reached neither of them.
                        if (stopAsked) coordinator.cancelGeneration()
                        next to nextSettings
                    }
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                finalStatus = MessageStatus.CANCELLED
            } catch (e: Exception) {
                finalStatus = MessageStatus.ERROR
                errorMsg = e.message ?: say(R.string.unexpected_generation_error)
            }

            val (finalAnswer, finalThinking) = synchronized(bufLock) {
                ansBuf.toString() to thinkBuf.toString().takeIf { it.isNotBlank() }
            }
            if (finalAnswer.isBlank()) {
                // Kept out of later prompts: only complete and incomplete replies count as part of the chat.
                if (finalStatus == MessageStatus.COMPLETE) {
                    errorMsg = say(R.string.the_model_returned_an_empty_reply_tap)
                } else if (finalStatus == MessageStatus.INCOMPLETE && finalThinking != null) {
                    errorMsg = say(R.string.the_reply_reached_its_limit_while_the)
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
            if (saved is ElvynResult.Err) errorMsg = say(R.string.the_reply_could_not_be_saved, saved.error.message)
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
            if (plan != null && finalStatus != MessageStatus.ERROR && finalAnswer.isNotBlank()) {
                try {
                    whileNobodyWaits(plan, finalAnswer, settings, conversationId, coroutineContext[Job])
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

    /**
     * Like [startGeneration], for a reply that is a picture. [make] tells how far it is and stops as soon as the answer to
     * that is false. [unfinished] stands in the chat if the app ends before the picture does.
     */
    fun startPicture(
        slot: TurnSlot,
        question: ChatMessage,
        unfinished: String,
        make: suspend (onProgress: (done: Int, all: Int) -> Boolean) -> MadePicture,
    ): ElvynResult<Unit> = synchronized(turnLock) {
        if (currentTurn.value !== slot || !slot.started.compareAndSet(false, true)) {
            return@synchronized ElvynResult.Err(ElvynError.Conflict(say(R.string.this_reply_was_cancelled_before_it_started)))
        }
        val placeholder = ChatMessage(
            id = ids.newId("msg"),
            conversationId = question.conversationId,
            projectId = question.projectId,
            parentMessageId = question.id,
            role = MessageRole.ASSISTANT,
            content = unfinished,
            modelId = ModelCatalog.PICTURES_ID,
            status = MessageStatus.STREAMING,
            createdAtMs = clock.nowMs(),
        )
        val stored = save(placeholder, updateActiveLeaf = true)
        if (stored is ElvynResult.Err) {
            currentTurn.compareAndSet(slot, null)
            return@synchronized ElvynResult.Err(ElvynError.DatabaseError(say(R.string.the_reply_could_not_be_stored, stored.error.message)))
        }
        showText("", null)
        dirty.set(false)
        // What is read ahead or summed up now is only a head start, and a picture should not wait for it.
        coordinator.cancelGeneration()
        stopAsked = false
        _state.value = ActiveGenerationSnapshot(
            isGenerating = true,
            conversationId = question.conversationId,
            placeholderMessageId = placeholder.id,
            modelId = ModelCatalog.PICTURES_ID,
            revision = placeholder.createdAtMs,
            picture = PictureProgress(0, 0),
        )
        activeJob = appScope.launch {
            val made = try {
                make { done, all ->
                    _state.update { it.copy(picture = PictureProgress(done, all)) }
                    !stopAsked
                }
            } catch (_: kotlinx.coroutines.CancellationException) {
                MadePicture("", stopped = true)
            } catch (e: Exception) {
                MadePicture(e.message ?: say(R.string.unexpected_generation_error))
            }
            val status = if (made.jpeg != null) MessageStatus.COMPLETE else if (made.stopped) MessageStatus.CANCELLED else MessageStatus.ERROR
            val message = placeholder.copy(content = if (made.stopped) ChatTurnPlanner.CANCELLED_BEFORE_OUTPUT else made.text, status = status)
            val saved = if (made.jpeg == null) save(message, updateActiveLeaf = false) else {
                val id = ids.newId("picture")
                val whole = message.copy(attachments = listOf(MessageAttachment(id, MessageAttachment.PHOTO, "Picture")))
                try { store.savePicture(whole, id, made.jpeg) } catch (e: Exception) { ElvynResult.Err(ElvynError.DatabaseError(e.message.orEmpty(), e)) }
            }
            if (saved is ElvynResult.Err) save(placeholder.copy(status = MessageStatus.ERROR), updateActiveLeaf = false)
            currentTurn.compareAndSet(slot, null)
            _state.value = ActiveGenerationSnapshot(
                errorMessage = if (saved is ElvynResult.Err) say(R.string.the_reply_could_not_be_saved, saved.error.message) else made.text.takeIf { status == MessageStatus.ERROR },
                endedAs = if (saved is ElvynResult.Err) MessageStatus.ERROR else status,
                revision = clock.nowMs(),
            )
        }
        ElvynResult.Ok(Unit)
    }

    /** Writes the summary of a chat that is nearly full and reads up to the next message. The next message ends both. */
    private suspend fun whileNobodyWaits(plan: ReplyPlan, reply: String, settings: GenerationSettings, chat: String, job: Job?) {
        // A message that is already on its way will read this text itself.
        fun <T> begin(prompt: List<PromptTurn>, work: () -> T): T? = synchronized(turnLock) {
            if (currentTurn.value != null || endingJob === job) return null
            readingAhead = prompt
            work()
        }
        val ask = plan.summaryAsk(reply)
        if (ask != null) {
            val summary = begin(FOR_NO_MESSAGE) {
                coordinator.generateStreamMessages(ask, settings.copy(maxNewTokens = LONGEST_SUMMARY, temperature = 0.2f, enableThinking = false), chat, quiet = true)
            } ?: return
            summary.collect { if (it is GenerationEvent.Completed && it.finishReason != GenerationFinishReason.REPEATING) plan.keepSummary(it.fullText) }
        }
        val next = plan.next(reply) ?: return
        begin(next) { coordinator.readAhead(next, settings) }?.invoke()
    }

    private fun showText(answer: String, thinking: String?) {
        synchronized(bufLock) {
            ansBuf.setLength(0)
            ansBuf.append(answer)
            thinkBuf.setLength(0)
            thinking?.let(thinkBuf::append)
        }
        dirty.set(true)
    }

    /** A failed write must not leave the chat stuck in "generating". */
    private fun save(message: ChatMessage, updateActiveLeaf: Boolean): ElvynResult<*> = try {
        store.save(message, updateActiveLeaf)
    } catch (e: Exception) {
        ElvynResult.Err(ElvynError.DatabaseError(e.message ?: "Database write failed.", e))
    }

    fun cancelGeneration() {
        stopAsked = true
        coordinator.cancelGeneration()
    }

    /** Also takes back a message that is still waiting for its model, which [cancelGeneration] does not. */
    fun stopTurn() {
        synchronized(turnLock) { currentTurn.value?.let(::releaseTurn) }
        cancelGeneration()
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
        cancelGeneration()
        val job = activeJob
        if (job != null && job.isActive) {
            job.join()
        }
    }

    private companion object {
        const val LONGEST_SUMMARY = 300

        /** No message was meant for the prompt of a summary, so every one ends it. */
        val FOR_NO_MESSAGE = listOf(PromptTurn("app", ""), PromptTurn("app", ""))
    }
}

/** Decides whether a reply that ended needs another prompt to be finished. */
private class ReplyGoes(private val plan: ReplyPlan?, private val settings: GenerationSettings) {
    private var left = settings.maxNewTokens
    private var goes = 1
    private var answers = false
    private var shrunk = false

    fun after(end: GenerationEvent?, answer: String, thinking: String): Pair<List<PromptTurn>, GenerationSettings>? {
        if (plan == null) return null
        if (end is GenerationEvent.Failed) {
            val error = end.error as? ElvynError.ContextOverflow ?: return null
            if (shrunk) return null
            shrunk = true
            return plan.smaller(error.requiredTokens) to settings
        }
        if (end !is GenerationEvent.Completed) return null
        left -= end.stats.decodeTokens
        val full = end.finishReason == GenerationFinishReason.CONTEXT_LIMIT
        if (!full && end.finishReason != GenerationFinishReason.MAX_OUTPUT_TOKENS) return null
        if (answer.isBlank()) {
            // It used all the room to think. Better an answer without more thinking than none.
            if (thinking.isBlank() || answers) return null
            answers = true
            return plan.goOn("", full) to settings.copy(enableThinking = false, maxNewTokens = maxOf(left, ANSWER_AFTER_THINKING))
        }
        if (!full || left <= 0 || goes++ >= MOST_GOES) return null
        return plan.goOn(answer, full) to settings.copy(enableThinking = false, maxNewTokens = left)
    }

    private companion object {
        /** With the smallest memory, about 8,000 tokens. */
        const val MOST_GOES = 12
        const val ANSWER_AFTER_THINKING = 1_024
    }
}
