package com.elvyn.app

import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.ModelVerificationState
import com.elvyn.core.models.ModelCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelSharingTest {
    private fun installed(id: String, sha: String? = ModelCatalog.findById(id)!!.expectedSha256) = InstalledModel(
        id = "mdl_1", catalogId = id, displayName = "x", publisher = "x", sourceLabel = "x", filePath = "/x.gguf", fileSizeBytes = 1, sha256 = sha,
        expectedSha256 = null, license = "x", verificationState = ModelVerificationState.VERIFIED_HASH, verificationNote = "", metadata = null, installedAtMs = 1,
    )

    @Test
    fun onlyOriginalFilesWhoseLicenceAllowsItArePassedOn() {
        val allowed = ModelCatalog.entries.filter { ModelSharing.entryFor(installed(it.id)) != null }
        assertEquals(setOf("Apache-2.0"), allowed.map { it.license }.toSet())
        assertTrue("qwen35-4b-q4km" in allowed.map { it.id })
        assertNull("another licence", ModelSharing.entryFor(installed(ModelCatalog.entries.first { it.license.startsWith("Llama") }.id)))
        assertNull("not the original", ModelSharing.entryFor(installed("qwen35-4b-q4km", sha = "0".repeat(64))))
        assertNull("never checked", ModelSharing.entryFor(installed("qwen35-4b-q4km", sha = null)))
        assertNull("the user's own file", ModelSharing.entryFor(installed("qwen35-4b-q4km").copy(catalogId = null)))
    }

    @Test
    fun theLicenceGoesWithTheFile() {
        val entry = ModelCatalog.findById("qwen35-4b-q4km")!!
        val note = ModelSharing.note(entry, "TERMS AND CONDITIONS")
        for (part in listOf(entry.displayName, entry.sourceRepo, entry.expectedSha256!!, "TERMS AND CONDITIONS")) assertTrue(part, part in note)
    }

    @Test
    fun aFileFromAFriendIsRecognised() {
        val entry = ModelCatalog.findById("qwen35-4b-q4km")!!
        assertEquals(entry, ModelCatalog.withDigest(entry.expectedSha256!!.uppercase()))
        assertNull(ModelCatalog.withDigest("0".repeat(64)))
    }
}
