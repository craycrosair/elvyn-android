package com.elvyn.core.models

import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.ModelFit
import com.elvyn.core.common.ModelVerificationState
import com.elvyn.core.common.PhoneMemory
import com.elvyn.core.common.WorkMode
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkModesTest {
    private fun installed(id: String, catalogId: String? = null, sha256: String? = null) = InstalledModel(
        id = id,
        catalogId = catalogId,
        displayName = id,
        publisher = "test",
        sourceLabel = "test",
        filePath = "/models/$id.gguf",
        fileSizeBytes = 1L,
        sha256 = sha256,
        expectedSha256 = null,
        license = "test",
        verificationState = ModelVerificationState.NOT_VERIFIED,
        verificationNote = "",
        metadata = null,
        installedAtMs = 0L,
    )

    @Test
    fun eachModeHasItsOwnLoadablePinnedModelAndInstructions() {
        val defaults = WorkMode.entries.map(WorkModes::defaultModel)
        assertEquals(WorkMode.entries.size, defaults.map { it.id }.toSet().size)
        assertEquals(WorkMode.entries.size, WorkMode.entries.map(WorkModes::instructions).toSet().size)
        for (entry in defaults) {
            assertTrue(entry.id, GgufMetadataParser.isArchitectureSupported(entry.architecture))
            assertTrue("${entry.id} must pin a revision", Regex("/resolve/[0-9a-f]{40}/").containsMatchIn(entry.downloadUrl))
            assertTrue(entry.id, entry.downloadUrl.endsWith("/${entry.filename}"))
        }
    }

    @Test
    fun missingModelAsksForADownloadEvenWhenAnotherModelIsLoaded() {
        val other = installed("other", catalogId = "qwen3-06b-q4km")
        for (mode in WorkMode.entries) {
            val target = WorkModes.resolve(mode, chosenModelId = null, installed = listOf(other), loadedModelId = "other")
            assertEquals(ModeModel.NeedsDownload(WorkModes.defaultModel(mode)), target)
        }
    }

    @Test
    fun modeUsesItsOwnModelAndSaysWhetherItMustBeLoaded() {
        val coding = installed("granite41-3b-q4km", catalogId = "granite41-3b-q4km")
        val everyday = installed("gemma4-e2b-q4km", catalogId = "gemma4-e2b-q4km")
        val both = listOf(everyday, coding)
        assertEquals(
            ModeModel.Installed(coding, isLoaded = false),
            WorkModes.resolve(WorkMode.CODING, null, both, loadedModelId = everyday.id),
        )
        assertEquals(
            ModeModel.Installed(coding, isLoaded = true),
            WorkModes.resolve(WorkMode.CODING, null, both, loadedModelId = coding.id),
        )
    }

    @Test
    fun chosenModelWinsUntilItIsRemoved() {
        val default = installed("qwen35-4b-uncensored-q4km", catalogId = "qwen35-4b-uncensored-q4km")
        val own = installed("mdl_own")
        assertEquals(
            ModeModel.Installed(own, isLoaded = false),
            WorkModes.resolve(WorkMode.PENTEST, own.id, listOf(default, own), loadedModelId = null),
        )
        assertEquals(
            ModeModel.Installed(default, isLoaded = false),
            WorkModes.resolve(WorkMode.PENTEST, own.id, listOf(default), loadedModelId = null),
        )
    }

    @Test
    fun importedCopyOfTheDefaultIsRecognisedByDigest() {
        val copy = installed("mdl_copy", sha256 = WorkModes.defaultModel(WorkMode.CODING).expectedSha256!!.uppercase())
        assertEquals(
            ModeModel.Installed(copy, isLoaded = false),
            WorkModes.resolve(WorkMode.CODING, null, listOf(copy), loadedModelId = null),
        )
    }

    @Test
    fun modeSettingsKeepTheUsersDefaultsAndAllowSlowReplies() {
        val defaults = GenerationSettings(contextLength = 2048, threads = 6, maxNewTokens = 700, temperature = 0.9f)
        val coding = WorkModes.settingsFor(WorkMode.CODING, defaults)
        assertEquals(WorkMode.CODING, coding.workMode)
        assertEquals(2048, coding.contextLength)
        assertEquals(6, coding.threads)
        assertEquals(700, coding.maxNewTokens)
        assertEquals(WorkModes.MIN_TIMEOUT_MILLIS, coding.timeoutMillis)
        assertEquals(0.9f, WorkModes.settingsFor(WorkMode.EVERYDAY, defaults).temperature)
        assertEquals(
            "A chat without a mode keeps every default but gets the same time to answer",
            defaults.copy(timeoutMillis = WorkModes.MIN_TIMEOUT_MILLIS),
            WorkModes.settingsFor(null, defaults),
        )
        assertEquals(900_000L, WorkModes.settingsFor(WorkMode.PENTEST, defaults.copy(timeoutMillis = 900_000L)).timeoutMillis)
    }

    @Test
    fun chatsSavedBeforeModesHaveNoneAndAModeSurvivesSaving() {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val old = json.decodeFromString<GenerationSettings>("""{"temperature":0.6,"contextLength":4096,"timeoutMillis":120000}""")
        assertNull(old.workMode)
        assertEquals(120_000L, old.timeoutMillis)
        assertEquals("An old chat must not be cut off after two minutes", WorkModes.MIN_TIMEOUT_MILLIS, WorkModes.withReplyTime(old).timeoutMillis)
        val saved = WorkModes.settingsFor(WorkMode.PENTEST, GenerationSettings())
        assertEquals(saved, json.decodeFromString<GenerationSettings>(json.encodeToString(saved)))
    }

    /** Android reports less than the size on the box: about 3.7 of 4 GB. */
    private fun phone(gigabytes: Double) = PhoneMemory(total = (gigabytes * 1024 * 1024 * 1024).toLong(), available = 0)

    @Test
    fun aPhoneThatCanLoadTheDefaultKeepsIt() {
        for (total in listOf(5.5, 7.3, 11.0, 15.0)) for (mode in WorkMode.entries) {
            assertEquals("$mode with $total GB", WorkModes.defaultModel(mode), WorkModes.modelFor(mode, phone(total)))
        }
        assertEquals(WorkModes.defaultModel(WorkMode.CODING), WorkModes.modelFor(WorkMode.CODING, memory = null))
    }

    /** The owner's choice of 2026-12-28. Qwen3.5 4B, the model before it, stays in the catalog for whoever chooses it. */
    @Test
    fun everydayUsesGemmaOnBigAndSmallPhonesAlike() {
        for (total in listOf(3.7, 7.3, 11.0)) assertEquals("gemma4-e2b-q4km", WorkModes.modelFor(WorkMode.EVERYDAY, phone(total)).id)
        val before = installed("qwen", catalogId = "qwen35-4b-q4km")
        val gemma = WorkModes.defaultModel(WorkMode.EVERYDAY)
        assertEquals(ModeModel.NeedsDownload(gemma), WorkModes.resolve(WorkMode.EVERYDAY, null, listOf(before), before.id, phone(11.0)))
        assertEquals(ModeModel.Installed(before, isLoaded = true), WorkModes.resolve(WorkMode.EVERYDAY, before.id, listOf(before), before.id, phone(11.0)))
    }

    @Test
    fun aSmallPhoneGetsAStandInThatItCanLoad() {
        val small = phone(3.7)
        val models = WorkMode.entries.map { WorkModes.modelFor(it, small) }
        assertEquals(listOf("gemma4-e2b-q4km", "qwen25-coder-15b-q4km", "qwen3-17b-abliterated-q4km"), models.map { it.id })
        for (entry in models) assertTrue(entry.id, WorkModes.fit(entry, small) !is ModelFit.TooBig)

        assertEquals("three gigabytes", "qwen35-2b-q4km", WorkModes.modelFor(WorkMode.EVERYDAY, phone(2.9)).id)
        assertEquals("two gigabytes", "bonsai2-2b-q20", WorkModes.modelFor(WorkMode.EVERYDAY, phone(1.9)).id)

        // The default is on the phone but cannot be loaded, so the mode must not pick it.
        val tooBig = installed("big", catalogId = WorkModes.defaultModel(WorkMode.CODING).id)
        assertEquals(
            ModeModel.NeedsDownload(models[1]),
            WorkModes.resolve(WorkMode.CODING, null, listOf(tooBig), loadedModelId = null, memory = small),
        )
        val standIn = installed("small", catalogId = models[1].id)
        assertEquals(
            ModeModel.Installed(standIn, isLoaded = false),
            WorkModes.resolve(WorkMode.CODING, null, listOf(tooBig, standIn), loadedModelId = null, memory = small),
        )
    }

    @Test
    fun aPhoneTooSmallForAllOfThemIsOfferedTheSmallestAndTold() {
        val tiny = phone(0.9)
        val entry = WorkModes.modelFor(WorkMode.EVERYDAY, tiny)
        assertEquals("qwen3-06b-q4km", entry.id)
        assertTrue(WorkModes.fit(entry, tiny) is ModelFit.TooBig)
    }
}
