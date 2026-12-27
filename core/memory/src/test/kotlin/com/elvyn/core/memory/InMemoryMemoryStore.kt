package com.elvyn.core.memory

import com.elvyn.core.common.Clock
import com.elvyn.core.common.DecisionRecord
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.IdGenerator
import com.elvyn.core.common.MemoryExtractionTask
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryRelation
import com.elvyn.core.common.MemoryRetrievalHit
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemorySource
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.PersistenceReceipt

/** Same scope and status rules as the SQL store, with keyword overlap standing in for FTS5. */
internal class InMemoryMemoryStore : MemoryStore {
    val records = linkedMapOf<String, MemoryRecord>()

    /** Makes every later write fail, like a full disk. */
    var writesFail = false

    override fun saveMemory(
        memory: MemoryRecord,
        sources: List<MemorySource>,
        reason: String,
        relation: MemoryRelation?,
        decision: DecisionRecord?,
    ): ElvynResult<PersistenceReceipt> {
        if (writesFail) return ElvynResult.Err(ElvynError.DatabaseError("disk full"))
        records[memory.id] = memory
        return ElvynResult.Ok(PersistenceReceipt("MEMORY", memory.id, memory.revision, memory.status.name, memory.updatedAtMs))
    }

    override fun saveAll(changes: List<Pair<MemoryRecord, String>>): ElvynResult<List<PersistenceReceipt>> {
        if (writesFail) return ElvynResult.Err(ElvynError.DatabaseError("disk full"))
        return ElvynResult.Ok(changes.map { (memory, reason) -> saveMemory(memory, emptyList(), reason, null, null).getOrNull()!! })
    }

    override fun getMemory(id: String) = records[id]

    override fun findActiveByEntityKey(entityKey: String, scope: MemoryScope, projectId: String?) =
        records.values.filter {
            it.entityKey == entityKey && it.scope == scope && it.projectId == projectId &&
                it.status in setOf(MemoryStatus.COMMITTED, MemoryStatus.PENDING_REVIEW)
        }

    override fun searchScoped(query: String, projectId: String?, includeGlobalIdentity: Boolean, limit: Int): List<MemoryRetrievalHit> {
        val terms = words(query)
        return records.values
            .filter { it.status == MemoryStatus.COMMITTED && (it.scope == MemoryScope.GLOBAL || it.projectId == projectId) }
            .map { MemoryRetrievalHit(it, words(it.content).intersect(terms).size.toDouble(), "TEST_FTS") }
            .filter { it.score > 0.0 }
            .sortedByDescending { it.score }
            .take(limit)
    }

    override fun listPinnedIdentity() = records.values.filter {
        it.scope == MemoryScope.GLOBAL && it.layer == MemoryLayer.IDENTITY && it.pinned && it.status == MemoryStatus.COMMITTED
    }

    override fun listAll(includeDeleted: Boolean) =
        records.values.filter { includeDeleted || it.status != MemoryStatus.DELETED }

    override fun deleteHard(memoryId: String): ElvynResult<PersistenceReceipt> {
        records.remove(memoryId)
        return ElvynResult.Ok(PersistenceReceipt("MEMORY", memoryId, 0, "DELETED", 1L))
    }

    override fun deleteAllHard(memoryIds: List<String>): ElvynResult<List<PersistenceReceipt>> {
        val missing = memoryIds.firstOrNull { it !in records }
        if (missing != null) return ElvynResult.Err(ElvynError.NotFound("Memory", missing))
        memoryIds.forEach { records.remove(it) }
        return ElvynResult.Ok(memoryIds.map { PersistenceReceipt("MEMORY", it, 0, "DELETED", 1L) })
    }

    override fun listQueuedTasks(limit: Int) = emptyList<MemoryExtractionTask>()
    override fun markTaskDone(taskId: String) = Unit
    override fun markTaskFailed(taskId: String, error: String) = Unit
    override fun markTaskSkipped(taskId: String, reason: String) = Unit

    private fun words(text: String) = text.lowercase().split(Regex("\\W+")).filter { it.length >= 3 }.toSet()
}

internal fun testEngine(store: MemoryStore): MemoryEngine {
    var n = 0
    return MemoryEngine(
        store,
        object : Clock { override fun nowMs() = 1_000L },
        object : IdGenerator { override fun newId(prefix: String) = "${prefix}_${++n}" },
    )
}
