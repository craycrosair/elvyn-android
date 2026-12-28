package com.elvyn.core.inference

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GenerationFinishReason
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.ModelResidencyRecord
import com.elvyn.core.common.PerformanceProfile
import com.elvyn.core.common.PhoneMemory
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.common.TokenStats
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class InferenceCoreTest {
    private class FakeEngine : InferenceEngine {
        val events = mutableListOf<String>()
        var loadedPath: String? = null
        var failGenerate = false
        var stuckLoadedAfterUnload = false
        var scriptedEvents: List<GenerationEvent>? = null
        var lastTurns: List<PromptTurn>? = null

        override fun isNativeAvailable() = true
        override fun isModelLoaded() = loadedPath != null
        override fun systemInfo() = "fake"
        override fun currentRssMb() = 1024L
        override fun peakRssMb() = 1200L
        override fun inspectGgufJson(filePath: String) = ElvynResult.Ok("{}")

        override suspend fun loadModel(modelId: String, filePath: String, contextLength: Int, threads: Int): ElvynResult<LoadedModelRuntimeInfo> {
            events += "LOAD:$modelId"
            loadedPath = filePath
            return ElvynResult.Ok(
                LoadedModelRuntimeInfo(
                    modelId = modelId,
                    modelPath = filePath,
                    contextLength = contextLength,
                    threads = threads,
                    loadTimeMs = 50L,
                    rssMbAfterLoad = 900L,
                    backendDescription = "fake",
                    nativeVerifiedLoaded = true,
                ),
            )
        }

        override suspend fun loadModelConfigured(modelId: String, filePath: String, config: EngineLoadConfig): ElvynResult<LoadedModelRuntimeInfo> {
            events += "LOAD:$modelId:${config.performanceProfile.name}:kvQ8=${config.quantizeKvCache}"
            loadedPath = filePath
            return ElvynResult.Ok(
                LoadedModelRuntimeInfo(
                    modelId = modelId,
                    modelPath = filePath,
                    contextLength = config.contextLength,
                    threads = config.threads,
                    loadTimeMs = 50L,
                    rssMbAfterLoad = 900L,
                    backendDescription = "fake",
                    performanceProfile = config.performanceProfile,
                    kvCacheType = if (config.quantizeKvCache) "Q8_0" else "F16",
                    batchSize = config.batchSize,
                    ubatchSize = config.ubatchSize,
                    prefixCacheEnabled = config.enablePrefixCache,
                    nativeVerifiedLoaded = true,
                ),
            )
        }

        override suspend fun unloadModel() {
            events += "UNLOAD:${loadedPath ?: "none"}"
            if (!stuckLoadedAfterUnload) {
                loadedPath = null
            }
        }

        override fun cancelGeneration() {
            events += "CANCEL"
        }

        override fun generate(systemPrompt: String, userPrompt: String, settings: GenerationSettings): Flow<GenerationEvent> = flow {
            val scripted = scriptedEvents
            scripted?.forEach { emit(it) }
            if (scripted != null) return@flow
            emit(GenerationEvent.PrefillStarted)
            if (failGenerate) {
                emit(GenerationEvent.Failed(ElvynError.NativeError(6, "boom")))
                return@flow
            }
            emit(GenerationEvent.Token("Hello"))
            emit(GenerationEvent.Completed("Hello", null, TokenStats(promptTokens = 5, decodeTokens = 1)))
        }

        override fun generateMessages(turns: List<PromptTurn>, settings: GenerationSettings): Flow<GenerationEvent> {
            lastTurns = turns
            return super.generateMessages(turns, settings)
        }
    }

    @Test
    fun scriptedStreamPreservesEveryPieceInOrderAndPropagatesFinishMetadata() = runTest {
        val fake = FakeEngine()
        val diagnostics = com.elvyn.core.common.GenerationDiagnostics(
            requestedOutputBudget = 1024,
            effectiveOutputBudget = 37,
            promptTokenCount = 4059,
            availableContext = 37,
            actualGeneratedTokenCount = 37,
            finishReason = GenerationFinishReason.CONTEXT_LIMIT,
            budgetReductionReason = "Reduced to remaining context capacity (37 tokens available).",
        )
        val pieces = listOf("A", "🙂", "終", "-", "tail")
        fake.scriptedEvents = buildList {
            add(GenerationEvent.PrefillStarted)
            pieces.forEach { add(GenerationEvent.Token(it)) }
            add(GenerationEvent.Completed(pieces.joinToString(""), null, TokenStats(4059, 37), GenerationFinishReason.CONTEXT_LIMIT, diagnostics))
        }
        val coord = InferenceCoordinator(fake)
        try {
            assertTrue(coord.loadOrSwitchModel("m1", "/a.gguf", 4096, 4).isOk)
            val events = coord.generateStream("sys", "prompt", GenerationSettings(maxNewTokens = 1024)).toList()
            assertEquals(pieces, events.filterIsInstance<GenerationEvent.Token>().map { it.text })
            val completed = events.filterIsInstance<GenerationEvent.Completed>().single()
            assertEquals("A🙂終-tail", completed.fullText)
            assertEquals(GenerationFinishReason.CONTEXT_LIMIT, completed.finishReason)
            assertEquals(37, completed.diagnostics?.effectiveOutputBudget)
            assertEquals(4059, completed.diagnostics?.promptTokenCount)
        } finally {
            coord.close()
        }
    }

    @Test
    fun scriptedCancellationRetainsPartialTextAndFinishReason() = runTest {
        val fake = FakeEngine()
        fake.scriptedEvents = listOf(
            GenerationEvent.PrefillStarted,
            GenerationEvent.Token("partial "),
            GenerationEvent.Token("🙂 output"),
            GenerationEvent.Cancelled("partial 🙂 output", TokenStats(decodeTokens = 4)),
        )
        val coord = InferenceCoordinator(fake)
        try {
            assertTrue(coord.loadOrSwitchModel("m1", "/a.gguf", 4096, 4).isOk)
            val events = coord.generateStream("", "", GenerationSettings()).toList()
            assertEquals("partial 🙂 output", events.filterIsInstance<GenerationEvent.Token>().joinToString("") { it.text })
            val cancelled = events.filterIsInstance<GenerationEvent.Cancelled>().single()
            assertEquals("partial 🙂 output", cancelled.partialText)
            assertEquals(GenerationFinishReason.CANCELLED, cancelled.finishReason)
        } finally {
            coord.close()
        }
    }

    @Test
    fun stopSequenceSplitAcrossPiecesIsRemovedWithoutDroppingAdjacentText() {
        val filter = StopSequenceFilter(listOf("<END>", "STOP"))
        val first = filter.push("Hi<EN")
        val second = filter.push("D>hidden")
        assertEquals("Hi", first.text + second.text)
        assertTrue(second.stopped)
        assertEquals("", filter.finish())
    }

    @Test
    fun thinkingParserHandlesSplitAndStreamingTags() {
        val (ans, think) = ThinkingTagParser.split("<think>step 1\nstep 2</think>\nFinal answer.")
        assertEquals("Final answer.", ans)
        assertEquals("step 1\nstep 2", think)

        val (plain, noThink) = ThinkingTagParser.split("No reasoning block")
        assertEquals("No reasoning block", plain)
        assertNull(noThink)

        val splitter = ThinkingStreamSplitter()
        val chunks = buildList {
            addAll(splitter.push("<thi"))
            addAll(splitter.push("nk>abc</th"))
            addAll(splitter.push("ink>done"))
            addAll(splitter.flush())
        }
        assertEquals(listOf(ParsedChunk("abc", true), ParsedChunk("done", false)), chunks)
    }

    @Test
    fun coordinatorUnloadsBeforeLoadingNextModel() = runTest {
        val fake = FakeEngine()
        val coord = InferenceCoordinator(fake)
        try {
            assertTrue(coord.loadOrSwitchModel("m1", "/a.gguf", 4096, 4).isOk)
            assertTrue(coord.loadOrSwitchModel("m2", "/b.gguf", 4096, 4).isOk)
            val unloadIdx = fake.events.indexOf("UNLOAD:/a.gguf")
            val load2Idx = fake.events.indexOfFirst { it.startsWith("LOAD:m2") }
            assertTrue("Expected unload before second load: ${fake.events}", unloadIdx in 0 until load2Idx)

            val genEvents = coord.generateStream("sys", "hi", GenerationSettings()).toList()
            assertTrue(genEvents.any { it is GenerationEvent.Completed })
            assertEquals(InferenceState.READY_RESIDENT, coord.state.value)
        } finally {
            coord.close()
        }
    }

    @Test
    fun residencySurvivesBackgroundingAndTrimCallbacksWithoutUnloading() = runTest {
        val fake = FakeEngine()
        val records = mutableListOf<ModelResidencyRecord>()
        val coord = InferenceCoordinator(fake, onResidencyChanged = { records += it })
        try {
            assertEquals(InferenceState.UNLOADED, coord.state.value)
            assertTrue(coord.loadOrSwitchModel("m1", "/a.gguf", 4096, 4).isOk)
            assertEquals(InferenceState.READY_RESIDENT, coord.state.value)
            assertFalse(records.last().cleanUnload)

            // Ordinary backgrounding and legacy OS trim callbacks must NOT unload the resident model.
            coord.onAppForegroundChanged(false)
            assertEquals(InferenceState.BACKGROUND_RESIDENT, coord.state.value)
            coord.recordMemoryTrim(80) // TRIM_MEMORY_COMPLETE
            coord.recordMemoryTrim(20) // TRIM_MEMORY_UI_HIDDEN
            assertTrue(fake.isModelLoaded())
            assertEquals(InferenceState.BACKGROUND_RESIDENT, coord.state.value)
            assertTrue(fake.events.none { it.startsWith("UNLOAD:") })

            coord.onAppForegroundChanged(true)
            assertEquals(InferenceState.READY_RESIDENT, coord.state.value)

            // Explicit unload verifies native handle release and records cleanUnload=true.
            assertTrue(coord.unloadModel())
            assertEquals(InferenceState.UNLOADED, coord.state.value)
            assertTrue(records.last().cleanUnload)
            assertNull(coord.loadedModel.value)
        } finally {
            coord.close()
        }
    }

    @Test
    fun aModelThatFailsItsSmokeTestIsNotReportedAsReclaimedByAndroidLater() = runTest {
        val records = mutableListOf<ModelResidencyRecord>()
        val fake = FakeEngine()
        val coord = InferenceCoordinator(fake, onResidencyChanged = { records += it })
        try {
            assertTrue(coord.loadOrSwitchModel("good", "/good.gguf", 4096, 4).isOk)
            assertEquals("good", records.last().modelId)
            fake.failGenerate = true
            assertTrue(coord.loadOrSwitchModel("bad", "/bad.gguf", 4096, 4, runSmokeTest = true).isErr)

            assertNull(coord.loadedModel.value)
            assertNull("The old model is gone too, so nothing may be recorded as resident", records.last().modelId)
            assertTrue(records.last().cleanUnload)
        } finally {
            coord.close()
        }
    }

    @Test
    fun aReplyIsRegisteredWithTheEngineBeforeItsStreamIsRead() = runTest {
        val fake = FakeEngine()
        val coord = InferenceCoordinator(fake)
        try {
            coord.generateStreamMessages(listOf(PromptTurn("user", "hi")), GenerationSettings())
            assertEquals("Stop must work from this moment on", 1, fake.lastTurns?.size)
        } finally {
            coord.close()
        }
    }

    @Test
    fun evictionAndFailedUnloadReportedHonestly() = runTest {
        val fake = FakeEngine()
        val coord = InferenceCoordinator(fake)
        try {
            val prev = ModelResidencyRecord(
                modelId = "m_prev",
                displayName = "Qwen3-1.7B",
                filePath = "/prev.gguf",
                pid = 1234,
                contextLength = 4096,
                threads = 4,
                performanceProfile = PerformanceProfile.BALANCED,
                cleanUnload = false,
            )
            coord.markEvictedBySystem(prev)
            assertEquals(InferenceState.EVICTED_BY_SYSTEM, coord.state.value)
            assertNull(coord.loadedModel.value)

            // Restoring transitions through RESTORING -> READY_RESIDENT
            assertTrue(coord.loadOrSwitchModel("m_prev", "/prev.gguf", 4096, 4, isRestore = true).isOk)
            assertEquals(InferenceState.READY_RESIDENT, coord.state.value)
            assertTrue(coord.lifecycleHistory.value.any { it.to == InferenceState.RESTORING })

            // If native runtime lies/fails to release handle, unload must NOT falsely report UNLOADED.
            fake.stuckLoadedAfterUnload = true
            assertFalse(coord.unloadModel())
            assertEquals(InferenceState.ERROR, coord.state.value)
        } finally {
            coord.close()
        }
    }

    @Test
    fun processInstanceIdDistinguishesReusedPidAndLongUnicodeStreamMatchesFinal() = runTest {
        val fake = FakeEngine()
        val longChunk = "ELVYN 🚀 こんにちは café — `val x = 42`\n".repeat(40)
        val pieces = longChunk.chunked(37)
        fake.scriptedEvents = buildList {
            add(GenerationEvent.PrefillStarted)
            pieces.forEach { add(GenerationEvent.Token(it)) }
            add(GenerationEvent.Completed(longChunk, null, TokenStats(promptTokens = 120, decodeTokens = pieces.size, prefixReusedTokens = 80)))
        }
        val persisted = mutableListOf<ModelResidencyRecord>()
        val coord = InferenceCoordinator(
            engine = fake,
            processInstanceId = "proc-uuid-A",
            onResidencyChanged = { persisted += it },
        )
        try {
            assertTrue(coord.loadOrSwitchModel("m1", "/a.gguf", 4096, 4).isOk)
            assertEquals("proc-uuid-A", persisted.last().processInstanceId)
            val events = coord.generateStreamMessages(listOf(PromptTurn("user", "Long unicode")), GenerationSettings()).toList()
            val streamed = events.filterIsInstance<GenerationEvent.Token>().joinToString("") { it.text }
            val completed = events.filterIsInstance<GenerationEvent.Completed>().single()
            assertEquals(longChunk, streamed)
            assertEquals(completed.fullText, streamed)
            assertEquals(80, completed.stats.prefixReusedTokens)
            assertEquals("proc-uuid-A", persisted.last().processInstanceId)
        } finally {
            coord.close()
        }
    }

    @Test
    fun aModelThatIsTooBigIsRefusedAndTheLoadedOneStays() = runTest {
        val small = java.io.File.createTempFile("small", ".gguf").apply { writeBytes(ByteArray(10)) }
        val big = java.io.File.createTempFile("big", ".gguf").apply { writeBytes(ByteArray(20)) }
        val gib = 1024L * 1024 * 1024
        var memory = PhoneMemory(8 * gib, 6 * gib)
        val fake = FakeEngine()
        val coord = InferenceCoordinator(fake, phoneMemory = { memory })
        try {
            assertTrue(coord.loadOrSwitchModel("small", small.path, 4096, 4).isOk)
            memory = PhoneMemory(gib, 0)
            val refused = coord.loadOrSwitchModel("big", big.path, 32768, 4)
            assertTrue((refused as ElvynResult.Err).error is ElvynError.OutOfMemory)
            assertEquals("small", coord.loadedModel.value?.modelId)
            assertEquals(InferenceState.READY_RESIDENT, coord.state.value)
            assertFalse(fake.events.any { it.startsWith("UNLOAD") })

            coord.unloadModel()
            assertFalse(coord.loadOrSwitchModel("big", big.path, 32768, 4).isOk)
            assertNull(coord.loadedModel.value)
            assertEquals(InferenceState.ERROR, coord.state.value)
        } finally {
            coord.close()
            small.delete()
            big.delete()
        }
    }

    @Test
    fun performanceProfilesConfigureDistinctEngineParamsAndMultiTurnPassedThrough() = runTest {
        val perf = EngineLoadConfig.fromSettings(GenerationSettings(performanceProfile = PerformanceProfile.PERFORMANCE))
        val bal = EngineLoadConfig.fromSettings(GenerationSettings(performanceProfile = PerformanceProfile.BALANCED))
        val eff = EngineLoadConfig.fromSettings(GenerationSettings(performanceProfile = PerformanceProfile.EFFICIENCY))
        assertTrue(perf.batchSize > bal.batchSize && bal.batchSize > eff.batchSize)
        assertFalse(perf.quantizeKvCache)
        assertTrue(bal.quantizeKvCache && eff.quantizeKvCache)

        val fake = FakeEngine()
        val coord = InferenceCoordinator(fake)
        try {
            assertTrue(coord.loadOrSwitchModel("m1", "/a.gguf", 4096, 4, configOverride = bal).isOk)
            val turns = listOf(
                PromptTurn("system", "Be concise."),
                PromptTurn("user", "Hi"),
                PromptTurn("assistant", "Hello!"),
                PromptTurn("user", "Name two colors."),
            )
            coord.generateStreamMessages(turns, GenerationSettings()).toList()
            assertEquals(turns, fake.lastTurns)
        } finally {
            coord.close()
        }
    }

    @Test
    fun aChatThatDoesNotFitIntoMemoryIsLoadedSmallerButNotSmallerThanAllowed() = runTest {
        val tried = mutableListOf<Int>()
        val engine = object : InferenceEngine by FakeEngine() {
            override suspend fun loadModelConfigured(modelId: String, filePath: String, config: EngineLoadConfig): ElvynResult<LoadedModelRuntimeInfo> {
                tried += config.contextLength
                return if (config.contextLength > 4096) ElvynResult.Err(ElvynError.OutOfMemory("no room"))
                else ElvynResult.Ok(LoadedModelRuntimeInfo(modelId, filePath, config.contextLength, 4, 1L, 1L, "fake"))
            }
        }
        val coord = InferenceCoordinator(engine)
        try {
            val automatic = coord.loadOrSwitchModel("m", "/m.gguf", 16384, 4, configOverride = EngineLoadConfig(contextLength = 16384, leastContextLength = 2048))
            assertEquals(4096, (automatic as ElvynResult.Ok).value.contextLength)
            assertEquals(listOf(16384, 8192, 4096), tried)
            tried.clear()
            assertFalse("a size that the user chose is not changed", coord.loadOrSwitchModel("m", "/m.gguf", 16384, 4).isOk)
            assertEquals(listOf(16384), tried)
        } finally {
            coord.close()
        }
    }

    /** A picture beside a big chat model would be the end of the app on a small phone. */
    @Test
    fun aPictureLetsTheChatModelMakeRoomOnlyWhenMemoryIsShort() = runTest {
        var free = 0L
        val engine = FakeEngine()
        val coordinator = InferenceCoordinator(engine, phoneMemory = { PhoneMemory(total = 12L shl 30, available = free) })
        free = 12L shl 30
        coordinator.loadOrSwitchModel("m1", "/m1.gguf", 2048, 4)
        free = 900L

        assertEquals("made", coordinator.alone(needs = 800) { "made" })
        assertEquals("m1", coordinator.loadedModel.value?.modelId)

        assertNull("Not while someone uses it", coordinator.alone(needs = 1_000, mayUnload = false) { "made" })
        assertEquals("m1", coordinator.loadedModel.value?.modelId)

        assertNull("Too little even then", coordinator.alone(needs = 1_000) { "made" })
        assertNull(coordinator.loadedModel.value)
        assertEquals(InferenceState.UNLOADED, coordinator.state.value)
        assertFalse(engine.isModelLoaded())
    }

    @Test
    fun everyEndOfAPictureIsKnownByItsNumber() {
        val rgb = ByteArray(3)
        assertTrue(pictureResult(0, rgb) { "" } is PictureResult.Done)
        assertEquals(PictureResult.Stopped, pictureResult(1, rgb) { "" })
        assertEquals("why", (pictureResult(2, rgb) { "why" } as PictureResult.Failed).why)
        assertEquals(PictureResult.TooHot, pictureResult(3, rgb) { "" })
        assertEquals(PictureResult.NotFitting, pictureResult(4, rgb) { "" })
    }
}
