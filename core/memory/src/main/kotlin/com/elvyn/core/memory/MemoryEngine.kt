package com.elvyn.core.memory

import com.elvyn.core.common.Clock
import com.elvyn.core.common.DecisionRecord
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.IdGenerator
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryRelation
import com.elvyn.core.common.MemoryRelationType
import com.elvyn.core.common.MemoryRetrievalHit
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemorySource
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.PersistenceReceipt
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.TextSafety
import com.elvyn.core.common.UuidIdGenerator
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.abs

@Serializable
data class MemoryExportBundle(
    val formatVersion: Int = 1,
    val exportedAtMs: Long,
    val memories: List<MemoryRecord>,
)

data class ProcessOutcome(
    val receipts: List<PersistenceReceipt>,
    val skippedDuplicates: Int,
    val pendingReviewCount: Int,
    val conflictsDetected: Int,
)

/**
 * Eight-layer model-independent persistent memory engine.
 * Lifecycle: OBSERVED -> QUEUED -> EXTRACTED -> CLASSIFIED -> DEDUPLICATED
 * -> CONFLICT_CHECKED -> PENDING_REVIEW | COMMITTED -> RETRIEVABLE -> SUPERSEDED | EXPIRED | DELETED
 */
class MemoryEngine(
    private val store: MemoryStore,
    private val clock: Clock = SystemClock,
    private val idGenerator: IdGenerator = UuidIdGenerator,
    private val idleExtractorLlm: IdleBatchExtractorLlm? = null,
) {
    private val json = Json { prettyPrint = true; ignoreUnknownKeys = true; encodeDefaults = true }

    /**
     * Processes a candidate turn immediately with Tier 0 deterministic extraction.
     * Never writes without returning a real database PersistenceReceipt.
     */
    fun processTurnTier0(
        text: String,
        sourceType: String,
        sourceId: String,
        activeProjectId: String?,
        autoCaptureEnabled: Boolean = true,
    ): ProcessOutcome {
        if (!autoCaptureEnabled) {
            return ProcessOutcome(emptyList(), 0, 0, 0)
        }
        val candidates = Tier0DeterministicExtractor.extract(text, sourceType, sourceId, activeProjectId)
        return ingestCandidates(candidates)
    }

    /**
     * Drains queued extraction tasks when idle/thermally safe using the optional Tier 1 extractor.
     */
    suspend fun drainQueuedExtractions(
        loadMessageText: (String) -> String?,
        limit: Int = 10,
    ): ProcessOutcome {
        val extractor = idleExtractorLlm ?: return ProcessOutcome(emptyList(), 0, 0, 0)
        if (!extractor.isReadyAndSafeForBackgroundWork()) return ProcessOutcome(emptyList(), 0, 0, 0)

        val allReceipts = mutableListOf<PersistenceReceipt>()
        var dupes = 0
        var pending = 0
        var conflicts = 0

        for (task in store.listQueuedTasks(limit)) {
            val text = loadMessageText(task.messageId)
            if (text.isNullOrBlank()) {
                store.markTaskSkipped(task.id, "Empty or deleted message")
                continue
            }
            try {
                val cands = extractor.extractCandidates(text, task.projectId)
                val outcome = ingestCandidates(cands)
                allReceipts += outcome.receipts
                dupes += outcome.skippedDuplicates
                pending += outcome.pendingReviewCount
                conflicts += outcome.conflictsDetected
                store.markTaskDone(task.id)
            } catch (e: Exception) {
                store.markTaskFailed(task.id, e.message ?: "Extraction error")
            }
        }
        return ProcessOutcome(allReceipts, dupes, pending, conflicts)
    }

    fun ingestCandidates(candidates: List<MemoryCandidate>): ProcessOutcome {
        val receipts = mutableListOf<PersistenceReceipt>()
        var dupes = 0
        var pending = 0
        var conflicts = 0
        val now = clock.nowMs()

        for (cand in candidates) {
            if (TextSafety.hasInjectionSignal(cand.content)) continue

            val existing = store.findActiveByEntityKey(cand.entityKey, cand.scope, cand.projectId)
            val exactDup = existing.firstOrNull { tokenJaccard(it.content, cand.content) >= 0.85 }
            if (exactDup != null && !cand.explicitForget) {
                dupes++
                continue
            }

            val hasConflict = existing.isNotEmpty() && exactDup == null
            if (hasConflict) conflicts++

            // Sensitive identity changes, conflicts, explicit forget requests, and high-impact decisions
            // always enter PENDING_REVIEW for explicit owner approval.
            val status = if (cand.sensitiveOrHighImpact || hasConflict || cand.explicitForget) {
                MemoryStatus.PENDING_REVIEW
            } else {
                MemoryStatus.COMMITTED
            }
            if (status == MemoryStatus.PENDING_REVIEW) pending++

            val memId = idGenerator.newId("mem")
            val record = MemoryRecord(
                id = memId,
                layer = cand.layer,
                scope = cand.scope,
                projectId = cand.projectId,
                entityKey = cand.entityKey,
                content = cand.content.trim(),
                status = status,
                importance = cand.importance.coerceIn(0f, 1f),
                confidence = cand.confidence.coerceIn(0f, 1f),
                pinned = cand.layer == MemoryLayer.IDENTITY && status == MemoryStatus.COMMITTED,
                revision = 1,
                observedAtMs = now,
                validFromMs = now,
                updatedAtMs = now,
            )
            val src = MemorySource(
                id = idGenerator.newId("src"),
                memoryId = memId,
                sourceType = cand.sourceType,
                sourceId = cand.sourceId,
                excerpt = cand.excerpt.take(400),
                createdAtMs = now,
            )
            val relation = if (hasConflict) {
                MemoryRelation(
                    id = idGenerator.newId("rel"),
                    fromMemoryId = memId,
                    toMemoryId = existing.first().id,
                    relationType = MemoryRelationType.CONTRADICTS,
                    note = "Detected competing value for entity key '${cand.entityKey}'",
                    createdAtMs = now,
                )
            } else {
                null
            }
            val decision = if (cand.layer == MemoryLayer.DECISION) {
                DecisionRecord(
                    id = idGenerator.newId("dec"),
                    memoryId = memId,
                    projectId = cand.projectId,
                    title = cand.decisionTitle ?: cand.content.take(64),
                    choice = cand.content,
                    rationale = cand.decisionRationale ?: "Captured from conversation",
                    rejectedOptions = cand.decisionAlternatives,
                    decidedAtMs = now,
                )
            } else {
                null
            }

            val saved = store.saveMemory(
                memory = record,
                sources = listOf(src),
                reason = if (hasConflict) "CONFLICT_PENDING_REVIEW" else "TIER0_EXTRACTED",
                relation = relation,
                decision = decision,
            )
            if (saved is ElvynResult.Ok) {
                receipts += saved.value
            }
        }
        return ProcessOutcome(receipts, dupes, pending, conflicts)
    }

    fun approvePending(memoryId: String, pin: Boolean = false): ElvynResult<PersistenceReceipt> {
        val current = store.getMemory(memoryId)
            ?: return ElvynResult.Err(com.elvyn.core.common.ElvynError.NotFound("Memory", memoryId))
        val now = clock.nowMs()
        // Supersede conflicting committed memories sharing the same entityKey and scope.
        val peers = store.findActiveByEntityKey(current.entityKey, current.scope, current.projectId)
            .filter { it.id != memoryId && it.status == MemoryStatus.COMMITTED }
        for (peer in peers) {
            store.saveMemory(
                memory = peer.copy(
                    status = MemoryStatus.SUPERSEDED,
                    supersededAtMs = now,
                    supersededById = memoryId,
                    revision = peer.revision + 1,
                    updatedAtMs = now,
                ),
                sources = emptyList(),
                reason = "SUPERSEDED_BY_$memoryId",
            )
        }
        return store.saveMemory(
            memory = current.copy(
                status = MemoryStatus.COMMITTED,
                pinned = pin || current.layer == MemoryLayer.IDENTITY,
                revision = current.revision + 1,
                updatedAtMs = now,
            ),
            sources = emptyList(),
            reason = "USER_APPROVED",
        )
    }

    fun rejectPending(memoryId: String): ElvynResult<PersistenceReceipt> {
        val current = store.getMemory(memoryId)
            ?: return ElvynResult.Err(com.elvyn.core.common.ElvynError.NotFound("Memory", memoryId))
        val now = clock.nowMs()
        return store.saveMemory(
            memory = current.copy(status = MemoryStatus.REJECTED, revision = current.revision + 1, updatedAtMs = now),
            sources = emptyList(),
            reason = "USER_REJECTED",
        )
    }

    fun editMemory(memoryId: String, newContent: String, pinned: Boolean): ElvynResult<PersistenceReceipt> {
        val current = store.getMemory(memoryId)
            ?: return ElvynResult.Err(com.elvyn.core.common.ElvynError.NotFound("Memory", memoryId))
        val now = clock.nowMs()
        return store.saveMemory(
            memory = current.copy(
                content = newContent.trim(),
                pinned = pinned,
                revision = current.revision + 1,
                updatedAtMs = now,
            ),
            sources = emptyList(),
            reason = "USER_EDIT",
        )
    }

    /**
     * Retrieves strictly scoped memories packed within the supplied token budget,
     * wrapped as untrusted data with explicit provenance citations.
     */
    fun retrieveForContext(
        query: String,
        projectId: String?,
        tokenBudget: Int = 600,
        includeGlobalIdentity: Boolean = true,
        limit: Int = 10,
    ): Pair<List<MemoryRetrievalHit>, String> {
        val pinned = if (includeGlobalIdentity) store.listPinnedIdentity() else emptyList()
        val ftsHits = store.searchScoped(query, projectId, includeGlobalIdentity, limit)
        val merged = linkedMapOf<String, MemoryRetrievalHit>()
        for (p in pinned) {
            merged[p.id] = MemoryRetrievalHit(p, 100.0, "PINNED_IDENTITY")
        }
        for (h in ftsHits) {
            if (h.memory.id !in merged) {
                merged[h.memory.id] = h
            }
        }
        val selected = mutableListOf<MemoryRetrievalHit>()
        var usedTokens = 0
        val sb = StringBuilder()
        for (hit in merged.values) {
            val fenced = renderForPrompt(hit)
            val cost = TextSafety.estimateTokens(fenced)
            if (usedTokens + cost > tokenBudget && selected.isNotEmpty()) break
            selected += hit
            usedTokens += cost
            sb.appendLine(fenced)
        }
        return selected to sb.toString().trim()
    }

    /** One memory as fenced data, exactly as [retrieveForContext] writes it. */
    fun renderForPrompt(hit: MemoryRetrievalHit): String {
        val line = "- [${hit.memory.layer.label} | ${hit.memory.scope.name} | rev ${hit.memory.revision}] ${hit.memory.content}"
        return TextSafety.fenceUntrustedData("memory", hit.memory.id, line)
    }

    /**
     * Expires stale WORKING memories older than workingTtlMs without touching pinned or IDENTITY items.
     */
    fun consolidateExpiredWorkingMemory(workingTtlMs: Long = 7L * 24L * 60L * 60L * 1000L): Int {
        val now = clock.nowMs()
        var expiredCount = 0
        for (mem in store.listAll(includeDeleted = false)) {
            if (mem.layer == MemoryLayer.WORKING && !mem.pinned && mem.status == MemoryStatus.COMMITTED) {
                val cutoff = mem.validUntilMs ?: (mem.updatedAtMs + workingTtlMs)
                if (now > cutoff) {
                    store.saveMemory(
                        mem.copy(status = MemoryStatus.EXPIRED, revision = mem.revision + 1, updatedAtMs = now),
                        emptyList(),
                        "CONSOLIDATION_EXPIRED",
                    )
                    expiredCount++
                }
            }
        }
        return expiredCount
    }

    fun exportJson(): String {
        val bundle = MemoryExportBundle(
            exportedAtMs = clock.nowMs(),
            memories = store.listAll(includeDeleted = false),
        )
        return json.encodeToString(bundle)
    }

    fun importJson(payload: String): ElvynResult<Int> = ElvynResult.catching {
        val bundle = json.decodeFromString<MemoryExportBundle>(payload)
        var imported = 0
        for (mem in bundle.memories) {
            if (TextSafety.hasInjectionSignal(mem.content)) continue
            if (mem.scope == MemoryScope.PROJECT && mem.projectId.isNullOrBlank()) continue
            val saved = store.saveMemory(mem, mem.sources, "USER_IMPORT")
            if (saved is ElvynResult.Ok) imported++
        }
        imported
    }

    fun tokenJaccard(a: String, b: String): Double {
        val ta = tokenize(a)
        val tb = tokenize(b)
        if (ta.isEmpty() && tb.isEmpty()) return 1.0
        val inter = ta.intersect(tb).size.toDouble()
        val union = ta.union(tb).size.toDouble()
        return if (union == 0.0) 0.0 else inter / union
    }

    private fun tokenize(text: String): Set<String> =
        text.lowercase()
            .replace(Regex("[^a-z0-9\\s]"), " ")
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .toSet()

    @Suppress("unused")
    private fun recencyBoost(observedAtMs: Long, nowMs: Long): Double {
        val ageDays = abs(nowMs - observedAtMs) / (24.0 * 3600.0 * 1000.0)
        return 1.0 / (1.0 + ageDays / 30.0)
    }
}
