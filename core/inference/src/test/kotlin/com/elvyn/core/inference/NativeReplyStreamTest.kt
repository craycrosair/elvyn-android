package com.elvyn.core.inference

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.TokenStats
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** The stream LlamaCppEngine really uses, with only the native library replaced. */
class NativeReplyStreamTest {
    private class FakeNative(
        private val code: Int = NativeStatus.OK,
        private val pieces: List<String> = emptyList(),
        private val metrics: NativeReplyMetrics = NativeReplyMetrics(),
        private val beforeText: (stopped: CountDownLatch) -> Unit = {},
    ) : NativeReply {
        val stopped = CountDownLatch(1)
        @Volatile var calls = 0

        override fun generate(number: Long, handler: (String) -> Boolean): Int {
            calls++
            beforeText(stopped)
            if (stopped.count == 0L) return NativeStatus.CANCELLED
            for (piece in pieces) if (!handler(piece)) return NativeStatus.CANCELLED
            return code
        }

        override fun stop(number: Long) = stopped.countDown()
        override fun metrics() = metrics
        override fun error(code: Int, metrics: NativeReplyMetrics) =
            if (code == 4) ElvynError.ContextOverflow(metrics.stats.promptTokens, metrics.contextLength) else ElvynError.NativeError(code, "native")
    }

    private fun events(native: NativeReply, numbers: ReplyNumbers = ReplyNumbers(), number: Long = numbers.next()) = runBlocking {
        withTimeout(10_000) { nativeReplyStream(number, numbers, GenerationSettings(), native).flowOn(Dispatchers.IO).toList() }
    }

    @Test
    fun aStopBeforeTheReplyStartsStillStopsIt() {
        val numbers = ReplyNumbers()
        val native = FakeNative(pieces = listOf("never"))
        val number = numbers.next()
        numbers.stopAll()

        assertTrue(events(native, numbers, number).last() is GenerationEvent.Cancelled)
        assertEquals("Native work must not start for a reply that was already stopped", 0, native.calls)
    }

    @Test
    fun aMissingNativeLibraryIsAnErrorAndNotAHang() {
        val stream = LlamaCppEngine().generateMessages(emptyList(), GenerationSettings())
        val events = runBlocking { withTimeout(10_000) { stream.flowOn(Dispatchers.IO).toList() } }
        assertTrue((events.single() as GenerationEvent.Failed).error is ElvynError.NativeError)
    }

    @Test
    fun aStopNeverReachesTheNextReply() {
        val numbers = ReplyNumbers()
        numbers.next()
        numbers.stopAll()
        val last = events(FakeNative(pieces = listOf("hello")), numbers).last()
        assertEquals("hello", (last as GenerationEvent.Completed).fullText)
    }

    @Test
    fun cancellingTheCollectorStopsNativeWorkBeforeTheFirstWord() = runBlocking {
        val started = CompletableDeferred<Unit>()
        // Reads the prompt "forever": only a stop from another thread can end it.
        val native = FakeNative(beforeText = { stopped -> started.complete(Unit); stopped.await(20, TimeUnit.SECONDS) })
        val executor = Executors.newSingleThreadExecutor()
        val numbers = ReplyNumbers()
        val job = launch(Dispatchers.Default) {
            nativeReplyStream(numbers.next(), numbers, GenerationSettings(), native).flowOn(executor.asCoroutineDispatcher()).collect { }
        }
        started.await()
        withTimeout(5_000) { job.cancelAndJoin() }
        assertEquals(0L, native.stopped.count)
        executor.shutdown()
    }

    @Test
    fun aPromptThatDoesNotFitFailsInsteadOfLookingLikeAnEmptyReply() {
        val native = FakeNative(code = 4, metrics = NativeReplyMetrics(TokenStats(promptTokens = 9000), contextLength = 4096))
        val failed = events(native).last() as GenerationEvent.Failed
        assertEquals(ElvynError.ContextOverflow(9000, 4096), failed.error)
    }

    @Test
    fun aReplyThatFillsTheContextStillCompletesWithItsText() {
        val done = events(FakeNative(code = NativeStatus.CONTEXT_LIMIT, pieces = listOf("part"))).last() as GenerationEvent.Completed
        assertEquals("part", done.fullText)
        assertEquals(GenerationFinishReason.CONTEXT_LIMIT, done.finishReason)
    }

    @Test
    fun aReplyThatEndsBecauseThePhoneIsTooHotKeepsItsText() {
        val done = events(FakeNative(code = NativeStatus.TOO_HOT, pieces = listOf("part"))).last() as GenerationEvent.Completed
        assertEquals("part", done.fullText)
        assertEquals(GenerationFinishReason.TOO_HOT, done.finishReason)
    }

    @Test
    fun aFinishedReplyLeavesNothingStoppedForTheNextOne() = runBlocking {
        val numbers = ReplyNumbers()
        val first = numbers.next()
        val second = numbers.next()
        async { nativeReplyStream(first, numbers, GenerationSettings(), FakeNative(pieces = listOf("a"))).toList() }.await()
        assertFalse(numbers.isStopped(second))
    }

    @Test
    fun aModelThatOnlyRepeatsItselfIsStopped() {
        val native = FakeNative(pieces = listOf("Sure. ") + List(1_000) { "and so on, " })
        val done = events(native).last() as GenerationEvent.Completed
        assertEquals("Sure. and so on,", done.fullText)
        assertEquals(GenerationFinishReason.REPEATING, done.finishReason)
    }
}
