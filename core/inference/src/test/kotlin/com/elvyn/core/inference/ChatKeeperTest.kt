package com.elvyn.core.inference

import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TokenStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class ChatKeeperTest {
    private val events = mutableListOf<String>()
    private var open = 0

    private fun native(size: Int) = NativeBytes(ByteBuffer.allocate(size)) { open-- }.also { open++ }

    private inner class Engine : InferenceEngine {
        override fun isNativeAvailable() = true
        override fun isModelLoaded() = false
        override fun systemInfo() = ""
        override fun currentRssMb() = 0L
        override fun peakRssMb() = 0L
        override fun inspectGgufJson(filePath: String) = ElvynResult.Ok("{}")
        override suspend fun loadModel(modelId: String, filePath: String, contextLength: Int, threads: Int) =
            ElvynResult.Ok(LoadedModelRuntimeInfo(modelId, filePath, contextLength, threads, 0, 0, "fake")).also { events += "load $modelId" }
        override suspend fun unloadModel() { events += "unload" }
        override fun cancelGeneration() = Unit
        override fun generate(systemPrompt: String, userPrompt: String, settings: GenerationSettings): Flow<GenerationEvent> = flow {
            events += "answer $userPrompt"
            emit(GenerationEvent.Completed("ok", null, TokenStats()))
        }
        override fun readAhead(turns: List<PromptTurn>, settings: GenerationSettings): () -> Unit = { events += "read ahead" }
        override fun packChat(leastTokens: Int, mostBytes: Long) = native(8)
        override fun allocate(bytes: Long) = native(bytes.toInt())
        override fun unpackChat(bytes: NativeBytes) = true.also { events += "restored" }
    }

    private val storage = object : ChatStorage {
        val kept = mutableSetOf<String>()
        override fun save(chat: String, stamp: String, data: ByteBuffer) {
            events += "save $chat"
            kept += "$chat $stamp"
        }
        override fun load(chat: String, stamp: String, allocate: (Long) -> ByteBuffer?): Boolean =
            ("$chat $stamp" in kept && allocate(8) != null).also { if (it) events += "bring $chat" }
    }

    private val coordinator = InferenceCoordinator(Engine(), chatStorage = storage)

    private suspend fun ask(chat: String?, text: String = "in $chat") =
        coordinator.generateStreamMessages(listOf(PromptTurn("user", text)), GenerationSettings(), chat).collect()

    private fun happened() = events.toList().also { events.clear() }

    @Test
    fun aChatIsPutAwayOnlyForAnotherOneAndComesBack() = runBlocking {
        coordinator.loadOrSwitchModel("m", "/m.gguf", 2048, 4)
        ask("a")
        ask("a")
        assertEquals("the same chat needs nothing", listOf("load m", "answer in a", "answer in a"), happened())
        ask("b")
        assertEquals(listOf("save a", "answer in b"), happened())
        ask("a")
        assertEquals(listOf("save b", "bring a", "restored", "answer in a"), happened())
        assertEquals("all native memory is given back", 0, open)
    }

    @Test
    fun leavingTheAppAndChangingTheModelKeepTheChatOnce() = runBlocking {
        coordinator.loadOrSwitchModel("m", "/m.gguf", 2048, 4)
        ask("a")
        coordinator.keepChat()
        coordinator.keepChat()
        assertEquals("nothing new the second time", listOf("load m", "answer in a", "save a"), happened())
        ask("a")
        coordinator.loadOrSwitchModel("n", "/n.gguf", 2048, 4)
        assertEquals("before the model goes", listOf("answer in a", "save a", "unload", "load n"), happened())
        ask("a")
        assertEquals("another model cannot use it", listOf("answer in a"), happened())
    }

    @Test
    fun whatIsReadAheadWithTheAppLeftIsKeptToo() = runBlocking {
        coordinator.loadOrSwitchModel("m", "/m.gguf", 2048, 4)
        ask("a")
        coordinator.readAhead(emptyList(), GenerationSettings())()
        assertEquals("nothing is put away while the app is open", listOf("load m", "answer in a", "read ahead"), happened())
        ask("a")
        coordinator.onAppForegroundChanged(false)
        coordinator.keepChat()
        coordinator.readAhead(emptyList(), GenerationSettings())()
        assertEquals(listOf("answer in a", "save a", "read ahead", "save a"), happened())
    }

    @Test
    fun whatWasDeletedIsNotPutAway() = runBlocking {
        coordinator.loadOrSwitchModel("m", "/m.gguf", 2048, 4)
        ask("a")
        coordinator.forgetChat()
        ask("b")
        coordinator.unloadModel()
        assertTrue(events.none { it == "save a" })
        assertTrue("save b" in events)
    }

    @Test
    fun aFailingStoreDoesNotStopTheReply() = runBlocking {
        val broken = object : ChatStorage {
            override fun save(chat: String, stamp: String, data: ByteBuffer) = throw java.io.IOException("full")
            override fun load(chat: String, stamp: String, allocate: (Long) -> ByteBuffer?): Boolean { allocate(8); throw java.io.IOException("gone") }
        }
        val fragile = InferenceCoordinator(Engine(), chatStorage = broken)
        fragile.loadOrSwitchModel("m", "/m.gguf", 2048, 4)
        for (chat in listOf("a", "b", "a")) fragile.generateStreamMessages(listOf(PromptTurn("user", "in $chat")), GenerationSettings(), chat).collect()
        assertEquals(listOf("load m", "answer in a", "answer in b", "answer in a"), happened())
        assertEquals(0, open)
    }
}
