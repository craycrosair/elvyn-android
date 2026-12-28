package com.elvyn.app

import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.Clock
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.IdGenerator
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TokenStats
import com.elvyn.core.inference.GenerationEvent
import com.elvyn.core.inference.InferenceCoordinator
import com.elvyn.core.inference.InferenceEngine
import com.elvyn.core.inference.LoadedModelRuntimeInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class GenerationSessionControllerTest {
    init { TestTexts.useEnglish() }

    private class ScriptedEngine(private val events: Flow<GenerationEvent>) : InferenceEngine {
        override fun isNativeAvailable() = true
        override fun isModelLoaded() = true
        override fun systemInfo() = "fake"
        override fun currentRssMb() = 0L
        override fun peakRssMb() = 0L
        override fun inspectGgufJson(filePath: String) = ElvynResult.Ok("{}")
        override suspend fun loadModel(modelId: String, filePath: String, contextLength: Int, threads: Int) =
            ElvynResult.Ok(LoadedModelRuntimeInfo(modelId, filePath, contextLength, threads, 1L, 1L, "fake"))
        override suspend fun unloadModel() = Unit
        override fun cancelGeneration() { cancels++ }
        override fun readAhead(turns: List<PromptTurn>, settings: GenerationSettings): () -> Unit = {
            readAhead += turns
            reading.countDown()
            finishReading.await()
        }

        val readAhead: MutableList<List<PromptTurn>> = Collections.synchronizedList(mutableListOf())
        val reading = CountDownLatch(1)
        val finishReading = CountDownLatch(1)
        @Volatile var cancels = 0

        override fun generate(systemPrompt: String, userPrompt: String, settings: GenerationSettings) = events
    }

    private val saved: MutableList<Pair<ChatMessage, Boolean>> = Collections.synchronizedList(mutableListOf())
    private var ids = 0

    private lateinit var engine: ScriptedEngine

    private fun controller(events: Flow<GenerationEvent>, saveFails: (ChatMessage) -> Boolean = { false }): GenerationSessionController {
        engine = ScriptedEngine(events)
        val coordinator = InferenceCoordinator(engine)
        runBlocking { coordinator.loadOrSwitchModel("m", "/m.gguf", 4096, 4) }
        engine.cancels = 0
        return GenerationSessionController(
            appScope = CoroutineScope(Dispatchers.Default),
            coordinator = coordinator,
            store = { message, leaf ->
                saved += message to leaf
                if (saveFails(message)) ElvynResult.Err(ElvynError.DatabaseError("disk full")) else ElvynResult.Ok(Unit)
            },
            clock = object : Clock { override fun nowMs() = 1L },
            ids = object : IdGenerator { override fun newId(prefix: String) = "$prefix-${ids++}" },
        )
    }

    private fun GenerationSessionController.start(slot: GenerationSessionController.TurnSlot = claimTurn()!!) = startGeneration(
        slot, "conv", null, "user-msg", "m", listOf(PromptTurn("user", "hi")), GenerationSettings(), emptyList(), emptyList(),
    )

    private fun GenerationSessionController.awaitEnd() = runBlocking { withTimeout(5_000) { state.first { !it.isGenerating && it.revision > 0 } } }

    private fun GenerationSessionController.run(): Pair<ChatMessage, String?> {
        assertTrue(start().isOk)
        val end = awaitEnd()
        return saved.last().first to end.errorMessage
    }

    private fun done(text: String, thinking: String? = null, reason: GenerationFinishReason = GenerationFinishReason.MODEL_END_TOKEN) =
        flowOf<GenerationEvent>(GenerationEvent.Completed(text, thinking, TokenStats(), reason))

    @Test
    fun anEmptyReplyIsAnErrorAndNotACompleteMessage() {
        val (message, banner) = controller(done("  ")).run()
        assertEquals("Must not enter the next prompt as something the model said", MessageStatus.ERROR, message.status)
        assertTrue(message.content.contains("empty reply"))
        assertEquals(message.content, banner)
    }

    @Test
    fun aReplyCutOffWhileThinkingSaysSo() {
        val (message, _) = controller(done("", "hmm", GenerationFinishReason.MAX_OUTPUT_TOKENS)).run()
        assertEquals(MessageStatus.ERROR, message.status)
        assertTrue(message.content.contains("still thinking"))
        assertEquals("hmm", message.thinkingContent)
    }

    @Test
    fun aPromptThatDoesNotFitIsReportedWithItsSize() {
        val (message, banner) = controller(flowOf(GenerationEvent.Failed(ElvynError.ContextOverflow(9000, 4096)))).run()
        assertEquals(MessageStatus.ERROR, message.status)
        assertTrue(banner!!.contains("9000") && banner.contains("4096"))
    }

    @Test
    fun aCutOffReplyKeepsItsText() {
        val (message, _) = controller(done("part of it", reason = GenerationFinishReason.CONTEXT_LIMIT)).run()
        assertEquals(MessageStatus.INCOMPLETE, message.status)
        assertEquals("part of it", message.content)
    }

    @Test
    fun finishingDoesNotMoveTheChatBackToThisReply() {
        controller(done("hello")).run()
        assertEquals(listOf(true, false), saved.map { it.second })
    }

    @Test
    fun aReplyThatCouldNotBeSavedIsReported() {
        val (_, banner) = controller(done("hello"), saveFails = { it.status == MessageStatus.COMPLETE }).run()
        assertTrue(banner!!.contains("could not be saved"))
    }

    private fun next(reply: String) = listOf(PromptTurn("user", "hi"), PromptTurn("assistant", reply), PromptTurn("user", "?"))

    private fun GenerationSessionController.startAndReadAhead(turns: List<PromptTurn>) = startGeneration(
        claimTurn()!!, "conv", null, "user-msg", "m", turns, GenerationSettings(), emptyList(), emptyList(), ::next,
    )

    @Test
    fun theNextPromptIsReadWhileNobodyWaits() {
        val controller = controller(done("hello"))
        controller.startAndReadAhead(listOf(PromptTurn("user", "hi")))
        assertEquals("The reply is shown before the head start begins", null, controller.awaitEnd().errorMessage)
        assertTrue(engine.reading.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(next("hello")), engine.readAhead)

        // The message it was meant for waits for it, because it needs the same text read.
        assertTrue(controller.startAndReadAhead(next("hello").dropLast(1) + PromptTurn("user", "and then?")).isOk)
        assertEquals(0, engine.cancels)
        engine.finishReading.countDown()
        controller.awaitEnd()
    }

    @Test
    fun anotherChatDoesNotWaitForTheHeadStart() {
        val controller = controller(done("hello"))
        controller.startAndReadAhead(listOf(PromptTurn("user", "hi")))
        assertTrue(engine.reading.await(5, TimeUnit.SECONDS))
        assertTrue(controller.startAndReadAhead(listOf(PromptTurn("user", "something else"))).isOk)
        assertEquals(1, engine.cancels)
        engine.finishReading.countDown()
        controller.awaitEnd()
    }

    @Test
    fun closingTheAppDataGetsNoHeadStart() {
        val controller = controller(done("hello"))
        val asked = CountDownLatch(1)
        val closing = CountDownLatch(1)
        controller.startGeneration(
            controller.claimTurn()!!, "conv", null, "user-msg", "m", listOf(PromptTurn("user", "hi")), GenerationSettings(),
            emptyList(), emptyList(),
        ) { asked.countDown(); closing.await(); next(it) }
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        runBlocking {
            val end = async(Dispatchers.Default) { controller.cancelAndAwait() }
            while (engine.cancels == 0) delay(1)
            closing.countDown()
            withTimeout(5_000) { end.await() }
        }
        assertTrue(engine.readAhead.isEmpty())
    }

    @Test
    fun aFailedReplyGetsNoHeadStart() {
        val controller = controller(done(" "))
        controller.startAndReadAhead(listOf(PromptTurn("user", "hi")))
        controller.awaitEnd()
        runBlocking { controller.cancelAndAwait() }
        assertTrue(engine.readAhead.isEmpty())
    }

    @Test
    fun onlyOneMessageCanBePreparedAtATime() {
        val controller = controller(done("hello"))
        val pool = Executors.newFixedThreadPool(8)
        val go = CountDownLatch(1)
        val claims = (1..8).map { pool.submit<Boolean> { go.await(); controller.claimTurn() != null } }
        go.countDown()
        assertEquals("A double tap must not send twice", 1, claims.count { it.get() })
        pool.shutdown()
    }

    @Test
    fun aClaimIsFreeAgainAfterTheReplyOrWhenNoReplyWasStarted() {
        val controller = controller(done("hello"))
        val unused = controller.claimTurn()!!
        assertNull(controller.claimTurn())
        controller.releaseTurn(unused)

        val slot = controller.claimTurn()!!
        assertTrue(controller.start(slot).isOk)
        controller.awaitEnd()
        assertNotNull(controller.claimTurn())
    }

    @Test
    fun releasingAStartedReplyDoesNotLetASecondOneIn() {
        val hold = CompletableDeferred<Unit>()
        val controller = controller(flow { hold.await(); emitAll(done("hello")) })
        val slot = controller.claimTurn()!!
        controller.start(slot)
        controller.releaseTurn(slot)
        assertNull(controller.claimTurn())
        assertTrue("The same claim cannot start two replies", controller.start(slot).isErr)
        hold.complete(Unit)
        controller.awaitEnd()
    }

    @Test
    fun aMessageStillBeingPreparedCannotReplyAfterShutdownWaited() = runBlocking {
        val controller = controller(done("hello"))
        val slot = controller.claimTurn()!!
        controller.cancelAndAwait()
        assertTrue(controller.start(slot).isErr)
        assertTrue("Nothing may be written once the database is about to close", saved.isEmpty())
    }

    @Test
    fun whoeverWaitsInTheBackgroundLearnsHowTheReplyEnded() = runBlocking {
        val hold = CompletableDeferred<Unit>()
        val controller = controller(flow { hold.await(); emitAll(done("hello")) })
        val slot = controller.claimTurn()!!
        val end = async(Dispatchers.Default) { controller.awaitEndOfTurn() }
        delay(50)
        assertTrue("the model may still be loading", end.isActive && controller.isBusyNow)
        controller.start(slot)
        hold.complete(Unit)
        assertEquals(MessageStatus.COMPLETE, withTimeout(5_000) { end.await() }?.endedAs)
        assertEquals("Your reply is ready", replyNotice(controller.state.value)?.first)
    }

    @Test
    fun aMessageThatGetsNoReplyIsNotAnnouncedAsTheLastOne() = runBlocking {
        val controller = controller(done("hello"))
        controller.run()
        val slot = controller.claimTurn()!!
        val end = async(Dispatchers.Default) { controller.awaitEndOfTurn() }
        delay(50)
        controller.releaseTurn(slot)
        assertNull(withTimeout(5_000) { end.await() })
        assertEquals("Your message got no reply", replyNotice(null)?.first)
    }

    @Test
    fun stopAlsoTakesBackAMessageThatWaitsForItsModel() {
        val controller = controller(done("hello"))
        val slot = controller.claimTurn()!!
        controller.stopTurn()
        assertTrue(controller.start(slot).isErr)
        assertTrue(saved.isEmpty())
    }

    @Test
    fun noticesNeverContainTheReplyAndAStopNeedsNone() {
        fun notice(status: MessageStatus, error: String? = null) = replyNotice(ActiveGenerationSnapshot(endedAs = status, errorMessage = error))
        assertNull(notice(MessageStatus.CANCELLED))
        assertEquals("A reply stopped early", notice(MessageStatus.INCOMPLETE, "Response incomplete: generation timed out.")?.first)
        assertEquals("A reply stopped early", notice(MessageStatus.COMPLETE, "The reply could not be saved: disk full")?.first)
        val broken = controller(flowOf(GenerationEvent.Failed(ElvynError.DatabaseError("secret words")))).run {
            run()
            replyNotice(state.value)
        }
        assertTrue(broken.toString(), broken != null && "secret" !in broken.toString())
    }
}
