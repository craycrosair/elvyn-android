package com.elvyn.core.inference

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.GenerationDiagnostics
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.TokenStats
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicLong

/**
 * Numbers every reply before it starts, so that Stop reaches the replies asked for so far and no later one.
 * Without the numbers, a Stop pressed before the native code began reading was forgotten (AUD-008).
 */
internal class ReplyNumbers {
    private val last = AtomicLong(0)
    private val stoppedThrough = AtomicLong(0)

    fun next(): Long = last.incrementAndGet()

    fun stop(through: Long) {
        stoppedThrough.accumulateAndGet(through, ::maxOf)
    }

    /** Stops every reply asked for so far and returns the newest of them. */
    fun stopAll(): Long = last.get().also(::stop)

    fun isNewest(number: Long): Boolean = last.get() == number

    fun isStopped(number: Long): Boolean = stoppedThrough.get() >= number
}

internal data class NativeReplyMetrics(
    val stats: TokenStats = TokenStats(),
    val contextLength: Int = 0,
    val effectiveOutputBudget: Int = 0,
    val availableContext: Int = 0,
)

/** The native side of one reply. [generate] blocks until the reply ends, calling its handler with each piece of text. */
internal interface NativeReply {
    fun isAvailable(): Boolean = true
    fun generate(number: Long, handler: (String) -> Boolean): Int
    fun stop(number: Long)
    fun metrics(): NativeReplyMetrics
    fun error(code: Int, metrics: NativeReplyMetrics): ElvynError
}

internal object NativeStatus {
    const val OK = 0
    const val CANCELLED = 5
    const val MAX_TOKENS = 8
    const val CONTEXT_LIMIT = 9
    const val TIMEOUT = 11
    const val TOO_HOT = 12
    const val PHOTO_MISSING = 13
}

internal fun nativeReplyStream(
    number: Long,
    numbers: ReplyNumbers,
    settings: GenerationSettings,
    native: NativeReply,
): Flow<GenerationEvent> = channelFlow {
    if (!native.isAvailable()) {
        send(GenerationEvent.Failed(ElvynError.NativeError(-1, "Native inference library is not loaded on this ABI.")))
        return@channelFlow
    }
    // This thread is blocked inside native code for the whole reply, so another one has to notice the cancellation.
    val stopWhenCancelled = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
        try {
            awaitCancellation()
        } finally {
            numbers.stop(number)
            native.stop(number)
        }
    }

    val rawBuffer = StringBuilder()
    val splitter = ThinkingStreamSplitter()
    val stopFilter = StopSequenceFilter(settings.stopSequences)
    val repeats = RepeatGuard()
    fun emitText(text: String) {
        rawBuffer.append(text)
        for (chunk in splitter.push(text)) {
            trySendBlocking(GenerationEvent.Token(chunk.text, chunk.isThinking)).getOrThrow()
        }
    }
    trySendBlocking(GenerationEvent.PrefillStarted).getOrThrow()

    val rc = if (numbers.isStopped(number)) {
        NativeStatus.CANCELLED
    } else {
        native.generate(number) { piece ->
            val filtered = stopFilter.push(piece)
            emitText(filtered.text)
            !numbers.isStopped(number) && !filtered.stopped && !repeats.push(filtered.text)
        }
    }

    emitText(stopFilter.finish())
    for (tail in splitter.flush()) {
        trySendBlocking(GenerationEvent.Token(tail.text, tail.isThinking)).getOrThrow()
    }
    val metrics = native.metrics()
    val stats = metrics.stats
    fun diagnostics(reason: GenerationFinishReason) = GenerationDiagnostics(
        requestedOutputBudget = settings.maxNewTokens,
        effectiveOutputBudget = metrics.effectiveOutputBudget.takeIf { it > 0 } ?: settings.maxNewTokens,
        promptTokenCount = stats.promptTokens,
        availableContext = metrics.availableContext,
        actualGeneratedTokenCount = stats.decodeTokens,
        finishReason = reason,
        budgetReductionReason = if (metrics.effectiveOutputBudget in 1 until settings.maxNewTokens) {
            "Reduced to remaining context capacity (${metrics.availableContext} tokens available)."
        } else null,
    )
    val finished = when (rc) {
        NativeStatus.OK -> GenerationFinishReason.MODEL_END_TOKEN
        NativeStatus.CANCELLED -> when {
            numbers.isStopped(number) -> GenerationFinishReason.CANCELLED
            stopFilter.stopped -> GenerationFinishReason.STOP_SEQUENCE
            repeats.keep != null -> GenerationFinishReason.REPEATING
            else -> GenerationFinishReason.CANCELLED
        }
        NativeStatus.MAX_TOKENS -> GenerationFinishReason.MAX_OUTPUT_TOKENS
        NativeStatus.CONTEXT_LIMIT -> GenerationFinishReason.CONTEXT_LIMIT
        NativeStatus.TIMEOUT -> GenerationFinishReason.TIMEOUT
        NativeStatus.TOO_HOT -> GenerationFinishReason.TOO_HOT
        else -> GenerationFinishReason.NATIVE_ERROR
    }
    // Later messages would see the copies and go on with them.
    if (finished == GenerationFinishReason.REPEATING) repeats.keep?.let(rawBuffer::setLength)
    val (answer, thinking) = ThinkingTagParser.split(rawBuffer.toString())
    trySendBlocking(
        when (finished) {
            GenerationFinishReason.CANCELLED -> GenerationEvent.Cancelled(answer, stats, diagnostics = diagnostics(finished))
            GenerationFinishReason.NATIVE_ERROR -> GenerationEvent.Failed(native.error(rc, metrics), diagnostics = diagnostics(finished))
            else -> GenerationEvent.Completed(answer, thinking, stats, finished, diagnostics(finished))
        },
    ).getOrThrow()
    stopWhenCancelled.cancel()
}.buffer(Channel.BUFFERED)
