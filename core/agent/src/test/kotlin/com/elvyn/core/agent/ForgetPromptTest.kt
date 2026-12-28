package com.elvyn.core.agent

import com.elvyn.core.common.DecisionRecord
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.MemoryExtractionTask
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryRelation
import com.elvyn.core.common.MemoryRetrievalHit
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemorySource
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.PersistenceReceipt
import com.elvyn.core.common.PromptTurn
import com.elvyn.core.memory.ForgetMatcher
import com.elvyn.core.memory.MemoryEngine
import com.elvyn.core.memory.MemoryStore
import com.elvyn.core.memory.isForgetRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AUD-002 with ADR-020: memories reach the prompt in two places, and a forgotten one must leave both. */
class ForgetPromptTest {
    private val store = Store()
    private val engine = MemoryEngine(store)

    @Test
    fun aForgottenMemoryLeavesThePinnedBlockAndTheNewestMessage() {
        // One sentence is saved twice: as a fact, found by search, and as a pinned identity memory.
        engine.processTurnTier0("Remember that I live in Kochi", "CONVERSATION_MESSAGE", "m1", null)
        val before = prompt("Where do I live?")
        assertTrue("pinned block", before.first().content.contains("Kochi"))
        assertTrue("newest message", before.last().content.contains("Kochi"))

        engine.processTurnTier0("Forget that I live in Kochi", "CONVERSATION_MESSAGE", "m2", null)
        val request = store.records.values.single { it.isForgetRequest }
        val stillThere = prompt("Where do I live?")
        assertEquals("an open request changes nothing and is never read itself", 2, stillThere.sumOf { it.content.split("Kochi").size - 1 })

        val ticked = ForgetMatcher.find(request, store.listAll()).filter { it.identicalWording }.map { it.memory.id }.toSet()
        assertTrue(engine.confirmForget(request.id, ticked).isOk)

        val after = prompt("Where do I live?")
        assertFalse(after.any { it.content.contains("Kochi") })
        assertEquals("nothing extra is left around the question", "Where do I live?", after.last().content)
    }

    /** Splits the hits the way MainViewModel does. */
    private fun prompt(question: String): List<PromptTurn> {
        val hits = engine.retrieveForContext(question, projectId = null).first
        val (pinned, relevant) = hits.partition { it.matchedBy == "PINNED_IDENTITY" }
        return ContextAssembler.assemble(
            userMessage = question,
            projectName = null,
            projectInstructions = null,
            memoryHits = hits,
            memoryBlockFenced = relevant.joinToString("\n", transform = engine::renderForPrompt),
            docCitations = emptyList(),
            activeSkills = emptyList(),
            rollingSummary = null,
            recentMessages = emptyList(),
            pinnedMemoryBlock = pinned.joinToString("\n", transform = engine::renderForPrompt),
        ).turns
    }

    private class Store : MemoryStore {
        val records = linkedMapOf<String, MemoryRecord>()

        override fun saveMemory(memory: MemoryRecord, sources: List<MemorySource>, reason: String, relation: MemoryRelation?, decision: DecisionRecord?): ElvynResult<PersistenceReceipt> {
            records[memory.id] = memory
            return ElvynResult.Ok(receipt(memory.id))
        }

        override fun saveAll(changes: List<Pair<MemoryRecord, String>>): ElvynResult<List<PersistenceReceipt>> =
            ElvynResult.Ok(changes.map { (memory, reason) -> saveMemory(memory, emptyList(), reason, null, null).getOrNull()!! })
        override fun getMemory(id: String) = records[id]
        override fun findActiveByEntityKey(entityKey: String, scope: MemoryScope, projectId: String?) =
            records.values.filter { it.entityKey == entityKey && it.scope == scope && it.projectId == projectId }
        override fun searchScoped(query: String, projectId: String?, includeGlobalIdentity: Boolean, limit: Int) =
            records.values
                .filter { it.status == MemoryStatus.COMMITTED && query.contains("live") && it.content.contains("live") }
                .map { MemoryRetrievalHit(it, 1.0, "FTS5") }
        override fun listPinnedIdentity() =
            records.values.filter { it.layer == MemoryLayer.IDENTITY && it.pinned && it.status == MemoryStatus.COMMITTED }
        override fun listAll(includeDeleted: Boolean) = records.values.toList()
        override fun deleteHard(memoryId: String): ElvynResult<PersistenceReceipt> {
            records.remove(memoryId)
            return ElvynResult.Ok(receipt(memoryId))
        }
        override fun deleteAllHard(memoryIds: List<String>): ElvynResult<List<PersistenceReceipt>> {
            memoryIds.forEach { records.remove(it) }
            return ElvynResult.Ok(memoryIds.map(::receipt))
        }
        override fun listQueuedTasks(limit: Int) = emptyList<MemoryExtractionTask>()
        override fun markTaskDone(taskId: String) = Unit
        override fun markTaskFailed(taskId: String, error: String) = Unit
        override fun markTaskSkipped(taskId: String, reason: String) = Unit

        private fun receipt(id: String) = PersistenceReceipt("MEMORY", id, 1, "OK", 1L)
    }
}
