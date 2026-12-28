package com.elvyn.app

import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.Clock
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.IdGenerator
import com.elvyn.core.common.MessageRole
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

    private class ScriptedEngine(private val events: (ask: List<PromptTurn>, settings: GenerationSettings) -> Flow<GenerationEvent>) : InferenceEngine {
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

        val asked: MutableList<Pair<List<PromptTurn>, GenerationSettings>> = Collections.synchronizedList(mutableListOf())

        override fun generate(systemPrompt: String, userPrompt: String, settings: GenerationSettings) = error("not used")
        override fun generateMessages(turns: List<PromptTurn>, settings: GenerationSettings): Flow<GenerationEvent> {
            asked += turns to settings
            return events(turns, settings)
        }
    }

    private val saved: MutableList<Pair<ChatMessage, Boolean>> = Collections.synchronizedList(mutableListOf())
    private val pictures: MutableMap<String, ByteArray> = Collections.synchronizedMap(mutableMapOf())
    private var ids = 0

    private lateinit var engine: ScriptedEngine

    private fun controller(events: Flow<GenerationEvent>, saveFails: (ChatMessage) -> Boolean = { false }) = controller(saveFails) { _, _ -> events }

    private fun controller(
        saveFails: (ChatMessage) -> Boolean = { false },
        events: (List<PromptTurn>, GenerationSettings) -> Flow<GenerationEvent>,
    ): GenerationSessionController {
        engine = ScriptedEngine(events)
        val coordinator = InferenceCoordinator(engine)
        runBlocking { coordinator.loadOrSwitchModel("m", "/m.gguf", 4096, 4) }
        engine.cancels = 0
        return GenerationSessionController(
            appScope = CoroutineScope(Dispatchers.Default),
            coordinator = coordinator,
            store = object : ReplyStore {
                override fun save(message: ChatMessage, updateActiveLeaf: Boolean): ElvynResult<*> {
                    saved += message to updateActiveLeaf
                    return if (saveFails(message)) ElvynResult.Err(ElvynError.DatabaseError("disk full")) else ElvynResult.Ok(Unit)
                }

                override fun savePicture(message: ChatMessage, id: String, jpeg: ByteArray): ElvynResult<*> {
                    pictures[id] = jpeg
                    return save(message, updateActiveLeaf = false)
                }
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
        claimTurn()!!, "conv", null, "user-msg", "m", turns, GenerationSettings(), emptyList(), emptyList(), Plan(),
    )

    /** Says in words what each prompt would be. */
    private open inner class Plan(val summaryOf: String? = null) : ReplyPlan {
        var summary: String? = null
        override fun goOn(written: String, full: Boolean) = listOf(PromptTurn("user", "hi"), PromptTurn("assistant", if (full) "...${written.takeLast(3)}" else written))
        override fun smaller(tokens: Int) = listOf(PromptTurn("user", "smaller than $tokens"))
        override fun next(reply: String): List<PromptTurn>? = this@GenerationSessionControllerTest.next(reply)
        override fun summaryAsk(reply: String) = if (reply == summaryOf) listOf(PromptTurn("user", "sum up")) else null
        override fun keepSummary(text: String) { summary = text }
    }

    private fun GenerationSessionController.startWith(plan: ReplyPlan, most: Int = 8192, thinking: Boolean = false, begun: ChatMessage? = null) = startGeneration(
        claimTurn()!!, "conv", null, "user-msg", "m", listOf(PromptTurn("user", "hi")), GenerationSettings(maxNewTokens = most, enableThinking = thinking),
        emptyList(), emptyList(), plan, begun,
    )

    private fun part(text: String, tokens: Int, reason: GenerationFinishReason, thinking: String? = null): Flow<GenerationEvent> = flowOf(
        GenerationEvent.Token(text, isThinking = false), GenerationEvent.Completed(text.trim(), thinking, TokenStats(decodeTokens = tokens, decodeMs = 10), reason),
    )

    @Test
    fun aReplyThatFillsTheModelGoesOnInTheSameMessage() {
        val parts = ArrayDeque(listOf(part("one two", 1500, GenerationFinishReason.CONTEXT_LIMIT), part(" three", 1500, GenerationFinishReason.CONTEXT_LIMIT), part("\n\nfour", 5, GenerationFinishReason.MODEL_END_TOKEN)))
        val controller = controller { _, _ -> parts.removeFirst() }
        controller.startWith(Plan(), thinking = true)
        assertNull("nothing for the user to do", controller.awaitEnd().errorMessage)
        val message = saved.last().first
        assertEquals("one two three\n\nfour", message.content)
        assertEquals(MessageStatus.COMPLETE, message.status)
        assertEquals("past the old limits of 1024 and 2048", 3005, message.tokenStats?.decodeTokens)
        assertEquals("one message, whatever it took", 1, saved.map { it.first.id }.distinct().size)
        assertEquals(listOf("hi", "...two", "...ree"), engine.asked.map { it.first.last().content })
        assertEquals("what is left of the whole", listOf(8192, 6692, 5192), engine.asked.map { it.second.maxNewTokens })
        assertEquals("the answer has begun, so it does not think again", listOf(true, false, false), engine.asked.map { it.second.enableThinking })
    }

    @Test
    fun aReplyThatNeverEndsStopsAtItsLimitAndCanBeContinued() {
        val controller = controller { _, settings -> part("more ", minOf(3000, settings.maxNewTokens), if (settings.maxNewTokens <= 3000) GenerationFinishReason.MAX_OUTPUT_TOKENS else GenerationFinishReason.CONTEXT_LIMIT) }
        controller.startWith(Plan())
        assertNotNull(controller.awaitEnd().errorMessage)
        val message = saved.last().first
        assertEquals(MessageStatus.INCOMPLETE, message.status)
        assertEquals(8192, message.tokenStats?.decodeTokens)
        assertTrue(ChatTurnPlanner.canGoOn(message))

        engine.finishReading.countDown()
        controller.startWith(Plan(), most = 3000, begun = message)
        controller.awaitEnd()
        val longer = saved.last().first
        assertEquals(message.id, longer.id)
        assertTrue(longer.content.startsWith(message.content) && longer.content.length > message.content.length)
        assertEquals(11192, longer.tokenStats?.decodeTokens)
        assertEquals("the old text stays in the database while more is written", message.content, saved.last { it.first.status == MessageStatus.STREAMING }.first.content)
    }

    @Test
    fun aModelThatWritesAWordAtATimeIsNotAskedForEver() {
        val controller = controller { _, _ -> part("a", 1, GenerationFinishReason.CONTEXT_LIMIT) }
        controller.startWith(Plan())
        controller.awaitEnd()
        assertEquals(12, engine.asked.size)
    }

    @Test
    fun aReplyThatOnlyThoughtStillGetsItsAnswer() {
        val parts = ArrayDeque(listOf(
            flowOf<GenerationEvent>(GenerationEvent.Completed("", "hmm", TokenStats(decodeTokens = 8192), GenerationFinishReason.MAX_OUTPUT_TOKENS)),
            part("yes", 1, GenerationFinishReason.MODEL_END_TOKEN),
        ))
        controller { _, _ -> parts.removeFirst() }.apply { startWith(Plan(), thinking = true) }.awaitEnd()
        val message = saved.last().first
        assertEquals("yes" to "hmm", message.content to message.thinkingContent)
        assertEquals(MessageStatus.COMPLETE, message.status)
        assertEquals(1024 to false, engine.asked.last().second.let { it.maxNewTokens to it.enableThinking })
    }

    @Test
    fun aPromptThatIsTooLongIsTriedOnceMoreInASmallerForm() {
        val tooLong = flowOf<GenerationEvent>(GenerationEvent.Failed(ElvynError.ContextOverflow(9000, 4096)))
        controller { ask, _ -> if (ask.last().content == "hi") tooLong else part("fits", 1, GenerationFinishReason.MODEL_END_TOKEN) }.apply { startWith(Plan()) }.awaitEnd()
        assertEquals("fits", saved.last().first.content)
        assertEquals("smaller than 9000", engine.asked.last().first.last().content)

        val end = controller { _, _ -> tooLong }.apply { startWith(Plan()) }.awaitEnd()
        assertTrue(end.errorMessage!!.contains("9000"))
        assertEquals(2, engine.asked.size)
    }

    @Test
    fun aFailureInALaterPartKeepsWhatWasWritten() {
        val parts = ArrayDeque(listOf(part("one", 1, GenerationFinishReason.CONTEXT_LIMIT), flowOf(GenerationEvent.Failed(ElvynError.NativeError(6, "broken")))))
        assertEquals("broken", controller { _, _ -> parts.removeFirst() }.apply { startWith(Plan()) }.awaitEnd().errorMessage)
        assertEquals("one" to MessageStatus.INCOMPLETE, saved.last().first.let { it.content to it.status })
    }

    @Test
    fun aStopBetweenTwoPartsAlsoStopsTheSecond() {
        var stop: () -> Unit = {}
        val plan = object : Plan() {
            override fun goOn(written: String, full: Boolean) = super.goOn(written, full).also { stop() }
        }
        val controller = controller { _, _ -> part("one", 1, GenerationFinishReason.CONTEXT_LIMIT) }
        stop = { stop = {}; controller.stopTurn(); engine.cancels = 0 }
        controller.startWith(plan)
        controller.awaitEnd()
        assertTrue("the second part was asked for after the Stop", engine.cancels > 0)
    }

    @Test
    fun aChatThatIsNearlyFullIsSummedUpAfterTheReply() {
        val plan = Plan(summaryOf = "hello")
        val controller = controller { ask, _ -> done(if (ask.last().content == "sum up") "they said hello" else "hello") }
        controller.startWith(plan)
        controller.awaitEnd()
        assertTrue("then it reads ahead as always", engine.reading.await(5, TimeUnit.SECONDS))
        assertEquals("they said hello", plan.summary)
        assertEquals("the summary is no message", listOf("hello"), saved.map { it.first.content }.filter { it.isNotEmpty() })
        engine.finishReading.countDown()
    }

    @Test
    fun aNewMessageDoesNotWaitForTheSummary() {
        val asked = CountDownLatch(1)
        val never = CompletableDeferred<Unit>()
        val controller = controller { ask, _ -> if (ask.last().content == "sum up") flow { asked.countDown(); never.await() } else done("hello") }
        controller.startWith(Plan(summaryOf = "hello"))
        controller.awaitEnd()
        assertTrue(asked.await(5, TimeUnit.SECONDS))
        controller.startWith(Plan())
        assertEquals(1, engine.cancels)
        never.complete(Unit)
        controller.awaitEnd()
    }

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
            object : Plan() {
                override fun next(reply: String): List<PromptTurn>? { asked.countDown(); closing.await(); return super.next(reply) }
            },
        )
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

    private fun GenerationSessionController.picture(make: suspend ((Int, Int) -> Boolean) -> MadePicture) = startPicture(
        claimTurn()!!, ChatMessage("user-msg", "conv", null, null, MessageRole.USER, "draw a fox", createdAtMs = 0L), "not finished", make,
    )

    @Test
    fun aPictureIsStoredWithItsMessageAndTellsHowFarItIs() {
        val controller = controller(done("not used"))
        val halfway = CompletableDeferred<Unit>()
        assertTrue(controller.picture { onProgress -> onProgress(4, 8); halfway.await(); MadePicture("Here it is", byteArrayOf(7)) }.isOk)
        val running = runBlocking { withTimeout(5_000) { controller.state.first { it.picture?.done == 4 } } }
        assertTrue(running.isGenerating)
        assertEquals("If the app ends now, this stays in the chat", "not finished", saved.single().first.content)
        assertNull("One at a time", controller.claimTurn())
        halfway.complete(Unit)
        val end = controller.awaitEnd()
        val (message, leaf) = saved.last()
        assertEquals(MessageStatus.COMPLETE, message.status)
        assertEquals("user-msg", message.parentMessageId)
        assertEquals(message.photoIds, pictures.keys.toList())
        assertEquals(false, leaf)
        assertNull(end.picture)
        assertEquals(MessageStatus.COMPLETE, end.endedAs)
        assertNotNull(controller.claimTurn())
    }

    @Test
    fun aStopReachesThePictureAtItsNextStep() {
        val controller = controller(done("not used"))
        val begun = CountDownLatch(1)
        controller.picture { onProgress ->
            begun.countDown()
            while (onProgress(1, 8)) delay(5)
            MadePicture("", stopped = true)
        }
        assertTrue(begun.await(5, TimeUnit.SECONDS))
        controller.stopTurn()
        assertEquals(MessageStatus.CANCELLED, controller.awaitEnd().endedAs)
        assertEquals(ChatTurnPlanner.CANCELLED_BEFORE_OUTPUT, saved.last().first.content)
    }

    @Test
    fun aPictureThatFailsOrCannotBeStoredSaysSo() {
        val failing = controller(done("not used"))
        failing.picture { error("broken file") }
        assertEquals("broken file", failing.awaitEnd().errorMessage)
        assertEquals(MessageStatus.ERROR, saved.last().first.status)

        val full = controller(done("not used"), saveFails = { it.status == MessageStatus.COMPLETE })
        full.picture { MadePicture("Here it is", byteArrayOf(7)) }
        assertTrue(full.awaitEnd().errorMessage!!.contains("could not be saved"))
        assertEquals("Not left as if it were still being made", MessageStatus.ERROR, saved.last().first.status)
    }
}
