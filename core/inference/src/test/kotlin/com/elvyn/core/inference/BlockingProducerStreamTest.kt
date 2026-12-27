package com.elvyn.core.inference

import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.HardwareTopologySnapshot
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TokenStats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * AUD-001 regression. LlamaCppEngine's stream blocks inside JNI for the whole reply. Nothing may collect it on the same
 * single thread, or tokens cannot stream and the producer deadlocks once the channel buffer (64 events) is full.
 * The stream under test is the engine's own, because a copy of its shape missed a wrapper that brought the hang back.
 */
class BlockingProducerStreamTest {
    /** The real engine's stream, with a loop standing in for native decode. */
    private class BlockingEngine(
        private val tokenCount: Int,
        private val afterFirstToken: () -> Unit = {},
    ) : InferenceEngine {
        @Volatile var producerThread: String? = null
        private var loaded = false

        override fun isNativeAvailable() = true
        override fun isModelLoaded() = loaded
        override fun systemInfo() = "fake"
        override fun hardwareTopology(): HardwareTopologySnapshot? = null
        override fun currentRssMb() = 0L
        override fun peakRssMb() = 0L
        override fun inspectGgufJson(filePath: String): ElvynResult<String> = ElvynResult.Ok("{}")
        override suspend fun loadModel(modelId: String, filePath: String, contextLength: Int, threads: Int) =
            loadModelConfigured(modelId, filePath, EngineLoadConfig(contextLength = contextLength, threads = threads))

        override suspend fun loadModelConfigured(
            modelId: String,
            filePath: String,
            config: EngineLoadConfig,
        ): ElvynResult<LoadedModelRuntimeInfo> {
            loaded = true
            return ElvynResult.Ok(
                LoadedModelRuntimeInfo(modelId, filePath, config.contextLength, config.threads, 1L, 1L, "fake"),
            )
        }

        override suspend fun unloadModel() { loaded = false }
        override fun cancelGeneration() = Unit
        override fun generate(systemPrompt: String, userPrompt: String, settings: GenerationSettings) = stream()
        override fun generateMessages(turns: List<PromptTurn>, settings: GenerationSettings) = stream()

        private fun stream(): Flow<GenerationEvent> = LlamaCppEngine().replyStream(
            GenerationSettings(),
            object : NativeReply {
                override fun generate(number: Long, handler: (String) -> Boolean): Int {
                    producerThread = Thread.currentThread().name
                    for (i in 0 until tokenCount) {
                        handler("t")
                        if (i == 0) afterFirstToken()
                    }
                    return NativeStatus.OK
                }

                override fun stop(number: Long) = Unit
                override fun metrics() = NativeReplyMetrics(TokenStats(decodeTokens = tokenCount))
                override fun error(code: Int, metrics: NativeReplyMetrics) = error("not expected")
            },
        )
    }

    private fun collect(engine: BlockingEngine, onToken: () -> Unit = {}): List<GenerationEvent>? = runBlocking {
        val coordinator = InferenceCoordinator(engine)
        assertTrue(coordinator.loadOrSwitchModel("m", "/m.gguf", 4096, 4).isOk)
        val events = java.util.Collections.synchronizedList(mutableListOf<GenerationEvent>())
        // Detached scope: a deadlocked producer must fail this test, not hang the suite.
        val job = CoroutineScope(Dispatchers.IO).async {
            coordinator.generateStreamMessages(listOf(PromptTurn("user", "hi")), GenerationSettings()).collect {
                events += it
                if (it is GenerationEvent.Token) onToken()
            }
        }
        withTimeoutOrNull(10_000L) { job.await(); events.toList() }
    }

    @Test
    fun repliesLongerThanTheChannelBufferComplete() {
        val engine = BlockingEngine(tokenCount = 1_000)
        val events = collect(engine)
        assertNotNull("Stream deadlocked before 1000 tokens were delivered", events)
        assertEquals(1_000, events!!.count { it is GenerationEvent.Token })
        assertTrue(events.last() is GenerationEvent.Completed)
        assertTrue("Native work must stay on its dedicated thread, was ${engine.producerThread}",
            engine.producerThread!!.startsWith("elvyn-native-inference"))
    }

    @Test
    fun firstTokenReachesTheCollectorWhileNativeIsStillGenerating() {
        val delivered = CountDownLatch(1)
        var streamedLive = false
        val engine = BlockingEngine(tokenCount = 3) { streamedLive = delivered.await(3, TimeUnit.SECONDS) }
        assertNotNull(collect(engine) { delivered.countDown() })
        assertTrue("First token was only delivered after native generation returned", streamedLive)
    }
}
