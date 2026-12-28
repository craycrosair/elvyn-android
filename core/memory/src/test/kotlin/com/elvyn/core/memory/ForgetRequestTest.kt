package com.elvyn.core.memory

import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemoryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The approved design: list matches, tick identical wording only, delete what the owner confirms. */
class ForgetRequestTest {
    private val store = InMemoryMemoryStore()
    private val engine = testEngine(store)

    private fun say(text: String, project: String? = null) =
        engine.processTurnTier0(text, "CONVERSATION_MESSAGE", "msg", project)

    private fun request() = store.records.values.single { it.isForgetRequest }
    private fun matches() = ForgetMatcher.find(request(), store.listAll())
    private fun ticked() = matches().filter { it.identicalWording }.map { it.memory.id }.toSet()
    private fun contents() = store.records.values.map { it.content }

    @Test
    fun confirmingDeletesEveryCopyWithTheSameWordingAndTheRequest() {
        say("Remember that I live in Kochi") // Saved twice: as a fact and as an identity preference.
        assertEquals(2, store.records.size)
        assertEquals(2, say("Can you forget that I live in Kochi?").forgetRequests.single().matchCount)
        for (name in listOf("Coco", "Elvyn")) assertEquals(2, say("Hey $name, forget that I live in Kochi").forgetRequests.single().matchCount)

        val receipts = engine.confirmForget(request().id, ticked()).getOrNull()!!

        assertEquals(2, receipts.size)
        assertTrue(store.records.isEmpty())
        assertEquals("", engine.retrieveForContext("Do I live in Kochi?", null).second)
        assertFalse(engine.exportJson().contains("Kochi"))
    }

    @Test
    fun similarWordingIsListedButNeverTicked() {
        add("mine", "I live in Kochi")
        add("sister", "My sister lives in Kochi")
        say("Forget that I live in Kochi")

        assertEquals(setOf("mine", "sister"), matches().map { it.memory.id }.toSet())
        assertEquals(setOf("mine"), ticked())
        engine.confirmForget(request().id, ticked())
        assertEquals(listOf("My sister lives in Kochi"), contents())
    }

    @Test
    fun looseRequestsFindTheRightMemoryAndSkipUnrelatedOnes() {
        add("coffee", "I prefer dark roast coffee")
        add("name", "Owner prefers to be called Asha.", key = "identity.user_name")
        add("bank", "My meeting with the bank is at ten")
        say("Forget my coffee preference")
        assertTrue(matches().first().memory.id == "coffee")
        assertFalse(matches().any { it.memory.id == "bank" || it.identicalWording })

        engine.rejectPending(request().id)
        say("Forget my name")
        assertEquals(listOf("name"), matches().map { it.memory.id })
    }

    @Test
    fun aProjectChatReachesItsProjectAndGlobalButNoOtherProject() {
        add("global", "The launch is in May")
        add("a", "The launch is in May", project = "a")
        add("b", "The launch is in May", project = "b")
        say("Forget that the launch is in May", project = "a")

        assertEquals(setOf("global", "a"), ticked())
        assertTrue(engine.confirmForget(request().id, setOf("a", "b")).isErr)
        assertEquals("A refused request must delete nothing", 4, store.records.size)
        assertTrue(engine.confirmForget(request().id, setOf("a", "global")).isOk)
        assertEquals(setOf("b"), store.records.keys)
    }

    @Test
    fun aGlobalChatNeverReachesProjectMemories() {
        add("a", "The launch is in May", project = "a")
        assertEquals(0, say("Forget that the launch is in May").forgetRequests.single().matchCount)
        assertEquals(setOf("a"), store.records.keys)
    }

    @Test
    fun nothingMatchingStoresNothingAndDeletesNothing() {
        add("m", "I prefer tea")
        for (text in listOf("Forget everything", "Forget that I live in Kochi", "Forget what I said earlier")) {
            assertEquals(text, 0, say(text).forgetRequests.single().matchCount)
            assertEquals(text, setOf("m"), store.records.keys)
        }
    }

    @Test
    fun everydayForgetItIsNotARequest() {
        add("m", "Let it move on")
        for (text in listOf("Forget it, let's move on", "forget about it", "Forget that!", "I always forget my keys")) {
            assertTrue(text, say(text).forgetRequests.isEmpty())
        }
    }

    @Test
    fun longRepetitiveMessagesDoNotOverflowOrStall() {
        for (text in listOf("please ", "forget that ", "so then and ", ". , ", " \n").map { it.repeat(20_000) }) {
            say(text + "x")
        }
    }

    @Test
    fun aFactBeforeTheRequestIsStillRemembered() {
        add("old", "I like coffee")
        say("Remember that I like tea, and forget that I like coffee")
        assertEquals(setOf("old"), ticked())
        assertTrue(contents().contains("I like tea"))
    }

    @Test
    fun savedNotesAndToolCallsCannotAskToForget() {
        add("m", "I live in Kochi")
        for (source in listOf("USER_DIRECT", "TOOL_RECEIPT")) {
            val out = engine.processTurnTier0("Remember my rule: forget that I live in Kochi", source, "x", null)
            assertTrue(source, out.forgetRequests.isEmpty())
        }
    }

    @Test
    fun repeatingARequestKeepsOneCardAndCancellingRemovesIt() {
        add("m", "I live in Kochi")
        repeat(2) { say("Forget that I live in Kochi") }
        assertTrue(engine.confirmForget(request().id, emptySet()).isErr)
        engine.rejectPending(request().id)
        assertEquals(setOf("m"), store.records.keys)
    }

    @Test
    fun wronglySavedRequestsLeavePromptsAndCanBeFinishedOrKept() {
        add("fact", "I live in Kochi")
        add("wrong", "I live in Kochi", key = "forget.live_in_kochi", pinned = true)
        add("edited", "I live in Delhi", key = "forget.live_in_pune", pinned = true)

        assertEquals(2, engine.reopenWronglySavedForgetRequests())
        assertEquals("Running it again changes nothing", 0, engine.reopenWronglySavedForgetRequests())

        assertEquals("Reopening must delete nothing", 3, store.records.size)
        assertEquals(listOf("fact"), engine.retrieveForContext("I live in Kochi Delhi", null).first.map { it.memory.id })

        assertTrue(engine.keepForgetRequestAsMemory("edited").isOk)
        assertFalse(store.records.getValue("edited").isForgetRequest)
        assertTrue(engine.confirmForget("wrong", setOf("fact")).isOk)
        assertEquals(setOf("edited"), store.records.keys)
    }

    private fun add(id: String, content: String, project: String? = null, key: String = "remember.$id", pinned: Boolean = false) {
        store.records[id] = MemoryRecord(
            id = id, layer = MemoryLayer.IDENTITY,
            scope = if (project == null) MemoryScope.GLOBAL else MemoryScope.PROJECT, projectId = project,
            entityKey = key, content = content, status = MemoryStatus.COMMITTED, importance = 0.8f, confidence = 0.9f,
            pinned = pinned, revision = 2, observedAtMs = 1L, validFromMs = 1L, updatedAtMs = 1L,
        )
    }
}
