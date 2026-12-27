package com.elvyn.core.memory

import com.elvyn.core.common.Clock
import com.elvyn.core.common.DecisionRecord
import com.elvyn.core.common.ElvynError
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
    val forgetRequests: List<ForgetRequestOutcome> = emptyList(),
    val failed: Int = 0,
)

/** What a backup import did with each record, so nothing is left out without a word (AUD-024). */
data class MemoryImportOutcome(
    val imported: Int,
    /** The phone already has this version or a newer one. */
    val alreadyHere: Int = 0,
    /** Reads like an instruction to the model. */
    val unsafe: Int = 0,
    /** Belongs to a project that is not on this phone. */
    val withoutProject: Int = 0,
    val failed: Int = 0,
)

/** [matchCount] is 0 when nothing saved matches; no request is stored then. [failed] means the request could not be stored. */
data class ForgetRequestOutcome(val text: String, val matchCount: Int, val failed: Boolean = false)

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
        // Asking to forget is an instruction, not capture, so it works while automatic capture is off.
        val candidates = Tier0DeterministicExtractor.extract(text, sourceType, sourceId, activeProjectId)
            .filter { autoCaptureEnabled || it.explicitForget }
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
        var failed = 0
        val forgets = mutableListOf<ForgetRequestOutcome>()
        val now = clock.nowMs()

        for (cand in candidates) {
            if (TextSafety.hasInjectionSignal(cand.content)) continue
            if (cand.explicitForget) {
                forgets += openForgetRequest(cand, now)
                continue
            }

            val existing = store.findActiveByEntityKey(cand.entityKey, cand.scope, cand.projectId)
            val exactDup = existing.firstOrNull { tokenJaccard(it.content, cand.content) >= 0.85 }
            if (exactDup != null) {
                dupes++
                continue
            }

            val hasConflict = existing.isNotEmpty()

            // Sensitive identity changes, conflicts, and high-impact decisions
            // always enter PENDING_REVIEW for explicit owner approval.
            val status = if (cand.sensitiveOrHighImpact || hasConflict) {
                MemoryStatus.PENDING_REVIEW
            } else {
                MemoryStatus.COMMITTED
            }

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
            when (saved) {
                is ElvynResult.Ok -> {
                    receipts += saved.value
                    if (hasConflict) conflicts++
                    if (status == MemoryStatus.PENDING_REVIEW) pending++
                }
                is ElvynResult.Err -> failed++
            }
        }
        return ProcessOutcome(receipts, dupes, pending, conflicts, forgets, failed)
    }

    /** Stores a request for the owner to confirm. Nothing is deleted here. */
    private fun openForgetRequest(cand: MemoryCandidate, now: Long): ForgetRequestOutcome {
        val request = MemoryRecord(
            id = idGenerator.newId("mem"),
            layer = cand.layer,
            scope = cand.scope,
            projectId = cand.projectId,
            entityKey = cand.entityKey,
            content = cand.content.trim(),
            status = MemoryStatus.PENDING_REVIEW,
            importance = cand.importance.coerceIn(0f, 1f),
            confidence = cand.confidence.coerceIn(0f, 1f),
            observedAtMs = now,
            validFromMs = now,
            updatedAtMs = now,
        )
        val matches = ForgetMatcher.find(request, store.listAll()).size
        if (matches == 0) return ForgetRequestOutcome(request.content, 0)

        val alreadyOpen = store.findActiveByEntityKey(request.entityKey, request.scope, request.projectId)
            .any { it.status == MemoryStatus.PENDING_REVIEW && sameWording(it, request) }
        if (!alreadyOpen) {
            val source = MemorySource(
                id = idGenerator.newId("src"),
                memoryId = request.id,
                sourceType = cand.sourceType,
                sourceId = cand.sourceId,
                excerpt = cand.excerpt.take(400),
                createdAtMs = now,
            )
            if (store.saveMemory(request, listOf(source), "FORGET_REQUESTED").isErr) {
                return ForgetRequestOutcome(request.content, matches, failed = true)
            }
        }
        return ForgetRequestOutcome(request.content, matches)
    }

    /**
     * Deletes the memories the owner ticked, and the request itself because it repeats the fact.
     * All or nothing. Every id must still match the request, so a stale screen cannot delete something else.
     */
    fun confirmForget(requestId: String, memoryIds: Set<String>): ElvynResult<List<PersistenceReceipt>> {
        val request = when (val found = pendingForgetRequest(requestId)) {
            is ElvynResult.Err -> return found
            is ElvynResult.Ok -> found.value
        }
        if (memoryIds.isEmpty()) return ElvynResult.Err(ElvynError.Validation("Tick at least one memory to forget."))
        val all = store.listAll()
        val matching = ForgetMatcher.find(request, all).map { it.memory.id }.toSet()
        if (!matching.containsAll(memoryIds)) {
            return ElvynResult.Err(ElvynError.Validation("These memories changed. Nothing was deleted; check the list again."))
        }
        // Older requests with the same wording hold another copy of the fact.
        val requests = all
            .filter { it.isForgetRequest && ForgetMatcher.inReach(request, it) && sameWording(it, request) }
            .map { it.id }
        return store.deleteAllHard((memoryIds + requests).toList())
            .map { receipts -> receipts.filter { it.entityId in memoryIds } }
    }

    /** For an entry an earlier version saved by mistake and the owner has since come to rely on. */
    fun keepForgetRequestAsMemory(requestId: String): ElvynResult<PersistenceReceipt> {
        val request = when (val found = pendingForgetRequest(requestId)) {
            is ElvynResult.Err -> return found
            is ElvynResult.Ok -> found.value
        }
        return store.saveMemory(
            memory = request.copy(
                layer = if (request.scope == MemoryScope.PROJECT) MemoryLayer.PROJECT else MemoryLayer.SEMANTIC,
                entityKey = Tier0DeterministicExtractor.normalizeEntityKey("remember", request.content),
                status = MemoryStatus.COMMITTED,
                revision = request.revision + 1,
                updatedAtMs = clock.nowMs(),
            ),
            sources = emptyList(),
            reason = "USER_KEPT",
        )
    }

    /**
     * Versions before AUD-002 was fixed saved approved requests as memories. This takes them out of use and
     * puts them back in review. It deletes nothing and is safe to run again.
     */
    fun reopenWronglySavedForgetRequests(): Int =
        store.listAll().filter { it.isForgetRequest && it.status == MemoryStatus.COMMITTED }.count {
            store.saveMemory(
                reopened(it).copy(revision = it.revision + 1, updatedAtMs = clock.nowMs()),
                emptyList(),
                "FORGET_REOPENED",
            ).isOk
        }

    private fun reopened(memory: MemoryRecord) =
        if (memory.isForgetRequest && memory.status == MemoryStatus.COMMITTED) {
            memory.copy(status = MemoryStatus.PENDING_REVIEW, pinned = false)
        } else {
            memory
        }

    private fun pendingForgetRequest(id: String): ElvynResult<MemoryRecord> {
        val request = store.getMemory(id) ?: return ElvynResult.Err(ElvynError.NotFound("Forget request", id))
        return if (request.isForgetRequest && request.status == MemoryStatus.PENDING_REVIEW) {
            ElvynResult.Ok(request)
        } else {
            ElvynResult.Err(ElvynError.Validation("This is not an open Forget request."))
        }
    }

    private fun sameWording(a: MemoryRecord, b: MemoryRecord) =
        ForgetMatcher.normalize(a.content) == ForgetMatcher.normalize(b.content)

    fun approvePending(memoryId: String, pin: Boolean = false): ElvynResult<PersistenceReceipt> {
        val current = store.getMemory(memoryId)
            ?: return ElvynResult.Err(ElvynError.NotFound("Memory", memoryId))
        if (current.isForgetRequest) {
            return ElvynResult.Err(ElvynError.Validation("A Forget request cannot be saved as a memory."))
        }
        val now = clock.nowMs()
        // Supersede conflicting committed memories sharing the same entityKey and scope.
        val peers = store.findActiveByEntityKey(current.entityKey, current.scope, current.projectId)
            .filter { it.id != memoryId && it.status == MemoryStatus.COMMITTED }
        val replaced = peers.map { peer ->
            peer.copy(
                status = MemoryStatus.SUPERSEDED,
                supersededAtMs = now,
                supersededById = memoryId,
                revision = peer.revision + 1,
                updatedAtMs = now,
            ) to "SUPERSEDED_BY_$memoryId"
        }
        val approved = current.copy(
            status = MemoryStatus.COMMITTED,
            pinned = pin || current.layer == MemoryLayer.IDENTITY,
            revision = current.revision + 1,
            updatedAtMs = now,
        )
        // Together, or a failure in between would leave neither the old value nor the new one in use (AUD-024).
        return store.saveAll(replaced + (approved to "USER_APPROVED")).map { it.last() }
    }

    /** For tools. A tool may delete Global memories and those of the project it was called from (AUD-013). */
    fun deleteFromProject(memoryId: String, projectId: String?): ElvynResult<PersistenceReceipt> {
        val memory = store.getMemory(memoryId)
            ?: return ElvynResult.Err(ElvynError.NotFound("Memory", memoryId))
        if (memory.scope == MemoryScope.PROJECT && memory.projectId != projectId) {
            return ElvynResult.Err(ElvynError.PermissionDenied("This memory belongs to another project. Nothing was deleted."))
        }
        return store.deleteHard(memoryId)
    }

    fun rejectPending(memoryId: String): ElvynResult<PersistenceReceipt> {
        val current = store.getMemory(memoryId)
            ?: return ElvynResult.Err(ElvynError.NotFound("Memory", memoryId))
        // A cancelled request goes away entirely; keeping it would keep another copy of the fact.
        if (current.isForgetRequest) return store.deleteHard(memoryId)
        val now = clock.nowMs()
        return store.saveMemory(
            memory = current.copy(status = MemoryStatus.REJECTED, revision = current.revision + 1, updatedAtMs = now),
            sources = emptyList(),
            reason = "USER_REJECTED",
        )
    }

    fun editMemory(memoryId: String, newContent: String, pinned: Boolean): ElvynResult<PersistenceReceipt> {
        val current = store.getMemory(memoryId)
            ?: return ElvynResult.Err(ElvynError.NotFound("Memory", memoryId))
        if (newContent.isBlank()) {
            return ElvynResult.Err(ElvynError.Validation("A memory cannot be empty. Use Delete to remove it."))
        }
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

    /**
     * Adds the memories of a backup. A memory that changed on this phone after the backup was made keeps its newer
     * version. [projectExists] tells which projects are on this phone, because a memory cannot be stored without its own.
     */
    fun importJson(payload: String, projectExists: (String) -> Boolean = { true }): ElvynResult<MemoryImportOutcome> =
        ElvynResult.catching {
            val bundle = json.decodeFromString<MemoryExportBundle>(payload)
            var out = MemoryImportOutcome(imported = 0)
            for (backup in bundle.memories) {
                val mem = reopened(backup)
                val here = store.getMemory(mem.id)
                val projectId = mem.projectId
                out = when {
                    TextSafety.hasInjectionSignal(mem.content) -> out.copy(unsafe = out.unsafe + 1)
                    mem.scope == MemoryScope.PROJECT && (projectId.isNullOrBlank() || !projectExists(projectId)) ->
                        out.copy(withoutProject = out.withoutProject + 1)
                    here != null && !mem.isNewerThan(here) -> out.copy(alreadyHere = out.alreadyHere + 1)
                    store.saveMemory(mem, mem.sources, "USER_IMPORT").isOk -> out.copy(imported = out.imported + 1)
                    else -> out.copy(failed = out.failed + 1)
                }
            }
            out
        }

    private fun MemoryRecord.isNewerThan(other: MemoryRecord) =
        updatedAtMs > other.updatedAtMs || (updatedAtMs == other.updatedAtMs && revision > other.revision)

    fun tokenJaccard(a: String, b: String): Double {
        val ta = tokenize(a)
        val tb = tokenize(b)
        if (ta.isEmpty() && tb.isEmpty()) return if (a.trim().equals(b.trim(), ignoreCase = true)) 1.0 else 0.0
        val inter = ta.intersect(tb).size.toDouble()
        val union = ta.union(tb).size.toDouble()
        return if (union == 0.0) 0.0 else inter / union
    }

    private fun tokenize(text: String): Set<String> = TextSafety.words(text).filter { it.length >= 2 }.toSet()

    @Suppress("unused")
    private fun recencyBoost(observedAtMs: Long, nowMs: Long): Double {
        val ageDays = abs(nowMs - observedAtMs) / (24.0 * 3600.0 * 1000.0)
        return 1.0 / (1.0 + ageDays / 30.0)
    }
}
