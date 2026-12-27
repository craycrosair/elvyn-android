package com.elvyn.core.memory

import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemoryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AUD-002: a request to forget something must never store it. Each case failed before the fix unless noted. */
class ForgetDefectTest {
    private val store = InMemoryMemoryStore()
    private val engine = testEngine(store)

    private fun say(text: String, project: String? = null, capture: Boolean = true) =
        engine.processTurnTier0(text, "CONVERSATION_MESSAGE", "msg", project, capture)

    private fun savedText() = store.records.values.filter { it.status == MemoryStatus.COMMITTED }.map { it.content }

    @Test
    fun approvingAForgetRequestDoesNotSaveIt() {
        store.records["m1"] = memory("m1", "Works from Kochi")
        say("Forget that I live in Kochi")
        val request = store.records.values.single { it.entityKey.startsWith("forget.") }

        engine.approvePending(request.id)

        assertEquals(listOf("Works from Kochi"), savedText())
    }

    @Test
    fun politeAndMultiLineForgetRequestsAreNotSavedAsMemories() {
        val requests = listOf(
            "Can you forget that I live in Kochi?",
            "Could you please forget I prefer tea",
            "Hey, forget that I hate mornings",
            "Please can you forget that I live in Kochi",
            "I moved last week, so forget that I live in Kochi",
            "You can forget that my name is Asha",
            "Stop remembering that I live in Kochi",
            "Delete the memory that I live in Kochi",
            "Forget that I live in Kochi.\nThanks",
        )
        for (text in requests) {
            store.records.clear()
            say(text)
            assertEquals("Saved from: $text", emptyList<String>(), store.records.values.map { it.content })
        }
    }

    /** Passed before the fix too: it guards the wording that sounds like Forget and means Remember. */
    @Test
    fun dontForgetStillRemembers() {
        for (text in listOf("Don't forget I prefer tea", "Please don't forget that I prefer tea", "Never forget I prefer tea")) {
            store.records.clear()
            say(text)
            assertTrue("Lost from: $text", savedText().any { it.contains("prefer tea") })
        }
    }

    @Test
    fun forgetWorksWhileAutomaticCaptureIsOff() {
        store.records["m1"] = memory("m1", "I live in Kochi")
        say("Forget that I live in Kochi", capture = false)
        assertEquals(1, store.records.values.count { it.entityKey.startsWith("forget.") })

        say("Remember that I like dosa", capture = false)
        assertFalse(store.records.values.any { it.content.contains("dosa") })
    }

    @Test
    fun importingABackupDoesNotBringBackAWronglySavedForgetRequest() {
        store.records["m1"] = memory("m1", "I live in Kochi", key = "forget.live_in_kochi", pinned = true)
        val backup = engine.exportJson()
        store.records.clear()

        assertTrue(engine.importJson(backup).isOk)

        assertEquals("", engine.retrieveForContext("Where do I live? Kochi?", null).second)
    }

    private fun memory(id: String, content: String, key: String = "remember.x", pinned: Boolean = false) = MemoryRecord(
        id = id, layer = MemoryLayer.IDENTITY, scope = MemoryScope.GLOBAL, projectId = null, entityKey = key,
        content = content, status = MemoryStatus.COMMITTED, importance = 0.8f, confidence = 0.9f, pinned = pinned,
        revision = 2, observedAtMs = 1L, validFromMs = 1L, updatedAtMs = 1L,
    )
}
