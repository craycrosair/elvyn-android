package com.elvyn.core.memory

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemoryStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AUD-013, AUD-024 and AUD-036: changes to memories are complete, stay in their project and are reported. */
class MemorySafetyTest {
    private val store = InMemoryMemoryStore()
    private val engine = testEngine(store)

    private fun note(text: String, project: String? = null) = engine.processTurnTier0("Remember $text", "USER_DIRECT", "n", project)

    private fun memory(id: String, project: String? = null, content: String = id, updatedAt: Long = 100, revision: Int = 1) = MemoryRecord(
        id = id,
        layer = if (project != null) MemoryLayer.PROJECT else MemoryLayer.SEMANTIC,
        scope = if (project != null) MemoryScope.PROJECT else MemoryScope.GLOBAL,
        projectId = project,
        entityKey = "remember.$id",
        content = content,
        status = MemoryStatus.COMMITTED,
        importance = 0.8f,
        confidence = 0.9f,
        revision = revision,
        observedAtMs = 1,
        validFromMs = 1,
        updatedAtMs = updatedAt,
    ).also { store.records[id] = it }

    @Test
    fun aFailedApprovalLeavesTheOldValueInUse() {
        val old = memory("old").copy(entityKey = "identity.city").also { store.records["old"] = it }
        val new = memory("new").copy(entityKey = "identity.city", status = MemoryStatus.PENDING_REVIEW).also { store.records["new"] = it }

        store.writesFail = true
        assertTrue(engine.approvePending("new").isErr)
        assertEquals(old, store.records["old"])
        assertEquals(new, store.records["new"])

        store.writesFail = false
        assertEquals("new", engine.approvePending("new").getOrNull()!!.entityId)
        assertEquals(MemoryStatus.SUPERSEDED, store.records["old"]!!.status)
        assertEquals(MemoryStatus.COMMITTED, store.records["new"]!!.status)
    }

    @Test
    fun aToolCannotDeleteAnotherProjectsMemory() {
        memory("atlas_fact", project = "atlas")
        memory("global_fact")

        assertTrue(engine.deleteFromProject("atlas_fact", "beacon").errorOrNull() is ElvynError.PermissionDenied)
        assertTrue(engine.deleteFromProject("atlas_fact", null).errorOrNull() is ElvynError.PermissionDenied)
        assertTrue(engine.deleteFromProject("missing", "atlas").errorOrNull() is ElvynError.NotFound)
        assertEquals(setOf("atlas_fact", "global_fact"), store.records.keys)

        assertTrue(engine.deleteFromProject("atlas_fact", "atlas").isOk)
        assertTrue(engine.deleteFromProject("global_fact", "atlas").isOk)
        assertTrue(store.records.isEmpty())
    }

    @Test
    fun anOldBackupDoesNotUndoNewerChanges() {
        memory("edited", content = "Lives in Kochi")
        memory("same")
        memory("deleted")
        memory("in_project", project = "gone")
        val backup = engine.exportJson()
        memory("edited", content = "Lives in Bengaluru", updatedAt = 200, revision = 2)
        store.records.remove("deleted")

        val out = engine.importJson(backup) { it != "gone" }.getOrNull()!!

        assertEquals(MemoryImportOutcome(imported = 1, alreadyHere = 2, withoutProject = 1), out)
        assertEquals("Lives in Bengaluru", store.records["edited"]!!.content)
        assertTrue("deleted" in store.records)
    }

    @Test
    fun aBackupStillReplacesAnOlderCopy() {
        memory("m", content = "new", updatedAt = 200, revision = 2)
        val backup = engine.exportJson()
        memory("m", content = "old", updatedAt = 100, revision = 1)
        assertEquals(1, engine.importJson(backup).getOrNull()!!.imported)
        assertEquals("new", store.records["m"]!!.content)
    }

    /** Only a to z counted as words, so any second memory in another script looked like a copy of the first. */
    @Test
    fun differentMemoriesInOtherScriptsAreBothKept() {
        val facts = listOf("എനിക്ക് ചായ ഇഷ്ടമാണ്", "എന്റെ സഹോദരി കൊച്ചിയിൽ താമസിക്കുന്നു", "मुझे सुबह दौड़ना पसंद है", "Я люблю чёрный чай", "我喜欢喝绿茶")
        for (fact in facts) assertEquals(fact, 1, note(fact).receipts.size)
        assertEquals(facts, store.records.values.map { it.content })
        assertEquals("The same fact again is still a duplicate", 1, note(facts[0]).skippedDuplicates)
    }

    @Test
    fun wordsThatDifferOnlyInVowelSignsAreNotTheSameWording() {
        // "shop" and "bite": the letters are equal, the vowel sign is not.
        assertFalse(ForgetMatcher.normalize("കട") == ForgetMatcher.normalize("കടി"))
        assertEquals(ForgetMatcher.normalize("എനിക്ക് ചായ."), ForgetMatcher.normalize(" എനിക്ക്  ചായ"))
    }

    @Test
    fun aNoteWithSeveralLinesIsSavedWhole() {
        val text = "Router setup:\nport 8443 is open\nthe backup runs at night"
        assertEquals(1, note(text).receipts.size)
        assertEquals(text, store.records.values.single().content)
    }

    @Test
    fun aChatMessageSavesOnlyTheLineThatAsks() {
        engine.processTurnTier0("Remember that I cannot eat peanuts.\nWhat should I cook tonight?", "CONVERSATION_MESSAGE", "m", null)
        assertEquals("I cannot eat peanuts", store.records.values.single().content)
    }

    @Test
    fun aSaveThatFailsIsCountedAndNotReportedAsSaved() {
        store.writesFail = true
        val out = note("the deploy password rotates monthly")
        assertEquals(1, out.failed)
        assertEquals(0, out.receipts.size + out.pendingReviewCount)
    }

    @Test
    fun aMemoryCannotBeEditedIntoNothing() {
        memory("m", content = "keep me")
        assertTrue(engine.editMemory("m", "  \n", pinned = false).isErr)
        assertEquals("keep me", store.records["m"]!!.content)
    }
}
