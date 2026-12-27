package com.elvyn.core.memory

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

/**
 * Storage boundary keeping :core:memory completely independent of Android, Compose, SQLCipher, and llama.cpp.
 */
interface MemoryStore {
    fun saveMemory(
        memory: MemoryRecord,
        sources: List<MemorySource>,
        reason: String,
        relation: MemoryRelation? = null,
        decision: DecisionRecord? = null,
    ): ElvynResult<PersistenceReceipt>

    /** Stores every change or none of them. Each pair is a memory and the reason for its new revision. */
    fun saveAll(changes: List<Pair<MemoryRecord, String>>): ElvynResult<List<PersistenceReceipt>>

    fun getMemory(id: String): MemoryRecord?
    fun findActiveByEntityKey(entityKey: String, scope: MemoryScope, projectId: String?): List<MemoryRecord>
    fun searchScoped(query: String, projectId: String?, includeGlobalIdentity: Boolean, limit: Int): List<MemoryRetrievalHit>
    fun listPinnedIdentity(): List<MemoryRecord>
    fun listAll(includeDeleted: Boolean = false): List<MemoryRecord>
    fun deleteHard(memoryId: String): ElvynResult<PersistenceReceipt>

    /** Deletes every record or none of them. An unknown id is an error. */
    fun deleteAllHard(memoryIds: List<String>): ElvynResult<List<PersistenceReceipt>>
    fun listQueuedTasks(limit: Int = 20): List<MemoryExtractionTask>
    fun markTaskDone(taskId: String)
    fun markTaskFailed(taskId: String, error: String)
    fun markTaskSkipped(taskId: String, reason: String)
}

/**
 * Optional Tier 1 model-assisted extractor reusing the ALREADY loaded active LLM when idle.
 * Implementations must never reserve a second large LLM in RAM.
 */
interface IdleBatchExtractorLlm {
    fun isReadyAndSafeForBackgroundWork(): Boolean
    suspend fun extractCandidates(userTurnText: String, projectId: String?): List<MemoryCandidate>
}

data class MemoryCandidate(
    val layer: MemoryLayer,
    val scope: MemoryScope,
    val projectId: String?,
    val entityKey: String,
    val content: String,
    val importance: Float,
    val confidence: Float,
    val sensitiveOrHighImpact: Boolean,
    val sourceType: String,
    val sourceId: String,
    val excerpt: String,
    val explicitForget: Boolean = false,
    val decisionTitle: String? = null,
    val decisionRationale: String? = null,
    val decisionAlternatives: List<String> = emptyList(),
)
