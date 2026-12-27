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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

class GenerationSessionControllerTest {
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
        override fun cancelGeneration() = Unit
        override fun generate(systemPrompt: String, userPrompt: String, settings: GenerationSettings) = events
    }

    private val saved: MutableList<Pair<ChatMessage, Boolean>> = Collections.synchronizedList(mutableListOf())
    private var ids = 0

    private fun controller(events: Flow<GenerationEvent>, saveFails: (ChatMessage) -> Boolean = { false }): GenerationSessionController {
        val coordinator = InferenceCoordinator(ScriptedEngine(events))
        runBlocking { coordinator.loadOrSwitchModel("m", "/m.gguf", 4096, 4) }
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

    private fun GenerationSessionController.run(): Pair<ChatMessage, String?> = runBlocking {
        val banner = CompletableDeferred<String?>()
        assertTrue(
            startGeneration("conv", null, "user-msg", "m", listOf(PromptTurn("user", "hi")), GenerationSettings(), emptyList(), emptyList()) { _, error ->
                banner.complete(error)
            },
        )
        val error = withTimeout(5_000) { banner.await() }
        saved.last().first to error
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
}
