package com.elvyn.core.database

import android.content.ContentValues
import android.database.Cursor
import com.elvyn.core.common.ActionReceipt
import com.elvyn.core.common.AgentStep
import com.elvyn.core.common.AgentTask
import com.elvyn.core.common.AgentTaskState
import com.elvyn.core.common.ApprovalRequest
import com.elvyn.core.common.ApprovalStatus
import com.elvyn.core.common.AuditEvent
import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.Clock
import com.elvyn.core.common.Conversation
import com.elvyn.core.common.DecisionRecord
import com.elvyn.core.common.DocumentChunk
import com.elvyn.core.common.DocumentCitation
import com.elvyn.core.common.DocumentParseStatus
import com.elvyn.core.common.DocumentRecord
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.ExtractionStatus
import com.elvyn.core.common.GenerationSettings
import com.elvyn.core.common.GgufMetadata
import com.elvyn.core.common.InstalledModel
import com.elvyn.core.common.MemoryExtractionTask
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryRelation
import com.elvyn.core.common.MemoryRelationType
import com.elvyn.core.common.MemoryRetrievalHit
import com.elvyn.core.common.MemoryRevision
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemorySource
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.MessageAttachment
import com.elvyn.core.common.MessageHit
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.ModelVerificationState
import com.elvyn.core.common.NightQuestion
import com.elvyn.core.common.PersistenceReceipt
import com.elvyn.core.common.Project
import com.elvyn.core.common.RiskTier
import com.elvyn.core.common.SkillDetail
import com.elvyn.core.common.SkillManifest
import com.elvyn.core.common.SystemClock
import com.elvyn.core.common.TextSafety
import com.elvyn.core.common.TokenStats
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import net.zetetic.database.sqlcipher.SQLiteDatabase

/**
 * Single encrypted repository facade backed by SQLCipher + FTS5.
 * Every project-scoped read enforces project_id filtering directly in SQL.
 * Every write returns a committed PersistenceReceipt.
 */
class ElvynDatabaseRepository(
    private val dbHelper: ElvynDatabaseHelper,
    private val clock: Clock = SystemClock,
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val db: SQLiteDatabase get() = dbHelper.writableDatabase

    // --- Settings ---

    fun getSetting(key: String, defaultValue: String): String =
        db.rawQuery("SELECT value FROM app_settings WHERE key = ?", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else defaultValue
        }

    fun setSetting(key: String, value: String): PersistenceReceipt {
        val now = clock.nowMs()
        val cv = ContentValues().apply {
            put("key", key)
            put("value", value)
            put("updated_at_ms", now)
        }
        db.insertWithOnConflict("app_settings", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        return PersistenceReceipt("SETTING", key, 1, "COMMITTED", now)
    }

    // --- Projects ---

    fun createProject(project: Project): ElvynResult<PersistenceReceipt> = dbTx {
        val cv = ContentValues().apply {
            put("id", project.id)
            put("name", project.name.trim())
            put("description", project.description.trim())
            put("instructions", project.instructions.trim())
            put("archived", if (project.archived) 1 else 0)
            put("created_at_ms", project.createdAtMs)
            put("updated_at_ms", project.updatedAtMs)
        }
        db.insertOrThrow("projects", null, cv)
        if (project.instructions.isNotBlank()) {
            val iv = ContentValues().apply {
                put("id", "${project.id}_inst_1")
                put("project_id", project.id)
                put("instruction_text", project.instructions.trim())
                put("revision", 1)
                put("created_at_ms", project.createdAtMs)
            }
            db.insertOrThrow("project_instructions", null, iv)
        }
        PersistenceReceipt("PROJECT", project.id, 1, "COMMITTED", project.updatedAtMs)
    }

    fun updateProjectInstructions(projectId: String, instructions: String): ElvynResult<PersistenceReceipt> = dbTx {
        val now = clock.nowMs()
        val nextRev = db.rawQuery(
            "SELECT COALESCE(MAX(revision), 0) + 1 FROM project_instructions WHERE project_id = ?",
            arrayOf(projectId),
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 1 }

        val cv = ContentValues().apply {
            put("instructions", instructions.trim())
            put("updated_at_ms", now)
        }
        val rows = db.update("projects", cv, "id = ?", arrayOf(projectId))
        if (rows == 0) error("Project not found: $projectId")

        val iv = ContentValues().apply {
            put("id", "${projectId}_inst_$nextRev")
            put("project_id", projectId)
            put("instruction_text", instructions.trim())
            put("revision", nextRev)
            put("created_at_ms", now)
        }
        db.insertOrThrow("project_instructions", null, iv)
        PersistenceReceipt("PROJECT", projectId, nextRev, "COMMITTED", now)
    }

    fun listProjects(includeArchived: Boolean = false): List<Project> {
        val sql = if (includeArchived) {
            "SELECT * FROM projects ORDER BY updated_at_ms DESC"
        } else {
            "SELECT * FROM projects WHERE archived = 0 ORDER BY updated_at_ms DESC"
        }
        return db.rawQuery(sql, emptyArray()).use { c ->
            buildList { while (c.moveToNext()) add(c.toProject()) }
        }
    }

    fun getProject(projectId: String): Project? =
        db.rawQuery("SELECT * FROM projects WHERE id = ?", arrayOf(projectId)).use { c ->
            if (c.moveToFirst()) c.toProject() else null
        }

    fun countChatsByProject(): Map<String, Int> =
        db.rawQuery(ElvynQueries.COUNT_CHATS_BY_PROJECT, emptyArray()).use { c ->
            buildMap { while (c.moveToNext()) put(c.getString(0), c.getInt(1)) }
        }

    /** Chats that are not deleted stay, outside any project. There is no default, because the owner decides each time (AUD-018). */
    fun deleteProject(projectId: String, deleteChats: Boolean): ElvynResult<Unit> = dbTx {
        if (deleteChats) db.execSQL(ElvynQueries.DELETE_CHATS_OF_PROJECT, arrayOf(projectId))
        db.execSQL(ElvynQueries.DELETE_PROJECT, arrayOf(projectId))
    }

    // --- Conversations & Messages ---

    fun upsertConversation(conv: Conversation): ElvynResult<PersistenceReceipt> = dbCall {
        val cv = ContentValues().apply {
            put("id", conv.id)
            if (conv.projectId != null) put("project_id", conv.projectId) else putNull("project_id")
            put("title", conv.title)
            if (conv.modelId != null) put("model_id", conv.modelId) else putNull("model_id")
            put("generation_settings_json", json.encodeToString(conv.generationSettings))
            if (conv.activeLeafMessageId != null) put("active_leaf_message_id", conv.activeLeafMessageId) else putNull("active_leaf_message_id")
            if (conv.rollingSummary != null) put("rolling_summary", conv.rollingSummary) else putNull("rolling_summary")
            put("archived", if (conv.archived) 1 else 0)
            put("created_at_ms", conv.createdAtMs)
            put("updated_at_ms", conv.updatedAtMs)
        }
        upsertById("conversations", conv.id, cv)
        PersistenceReceipt("CONVERSATION", conv.id, 1, "COMMITTED", conv.updatedAtMs)
    }

    fun listConversations(
        projectId: String? = null,
        filterByProject: Boolean = false,
        includeArchived: Boolean = false,
    ): List<Conversation> {
        val archClause = if (includeArchived) "" else " AND archived = 0"
        val (sql, args) = when {
            filterByProject && projectId != null ->
                "SELECT * FROM conversations WHERE project_id = ?$archClause ORDER BY updated_at_ms DESC" to arrayOf(projectId)
            filterByProject && projectId == null ->
                "SELECT * FROM conversations WHERE project_id IS NULL$archClause ORDER BY updated_at_ms DESC" to emptyArray()
            includeArchived ->
                "SELECT * FROM conversations ORDER BY updated_at_ms DESC" to emptyArray()
            else ->
                "SELECT * FROM conversations WHERE archived = 0 ORDER BY updated_at_ms DESC" to emptyArray()
        }
        return db.rawQuery(sql, args).use { c ->
            buildList { while (c.moveToNext()) add(c.toConversation()) }
        }
    }

    fun renameConversation(conversationId: String, newTitle: String): ElvynResult<PersistenceReceipt> = dbCall {
        val clean = newTitle.trim().take(120)
        require(clean.isNotEmpty()) { "Conversation title cannot be empty." }
        val now = clock.nowMs()
        val cv = ContentValues().apply {
            put("title", clean)
            put("updated_at_ms", now)
        }
        val rows = db.update("conversations", cv, "id = ?", arrayOf(conversationId))
        if (rows == 0) error("Conversation not found: $conversationId")
        PersistenceReceipt("CONVERSATION", conversationId, 1, "RENAMED", now)
    }

    /** What the model wrote about the chat for later (`ChatSummaries`). Not a change that the user made, so the chat keeps its place in the list. */
    fun setRollingSummary(conversationId: String, summary: String): ElvynResult<Unit> = dbCall {
        db.update("conversations", ContentValues().apply { put("rolling_summary", summary) }, "id = ?", arrayOf(conversationId))
        Unit
    }

    fun setConversationArchived(conversationId: String, archived: Boolean): ElvynResult<PersistenceReceipt> = dbCall {
        val now = clock.nowMs()
        val cv = ContentValues().apply {
            put("archived", if (archived) 1 else 0)
            put("updated_at_ms", now)
        }
        val rows = db.update("conversations", cv, "id = ?", arrayOf(conversationId))
        if (rows == 0) error("Conversation not found: $conversationId")
        PersistenceReceipt("CONVERSATION", conversationId, 1, if (archived) "ARCHIVED" else "UNARCHIVED", now)
    }

    /**
     * Marks any orphaned STREAMING messages left by a prior crash or OS process kill as INCOMPLETE
     * so the UI never displays a stuck active stream after cold restart.
     */
    fun recoverInterruptedStreamingMessages(): ElvynResult<Int> = dbTx {
        val now = clock.nowMs()
        val ids = db.rawQuery(
            "SELECT id, content FROM messages WHERE status = 'STREAMING'",
            emptyArray(),
        ).use { c ->
            buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) }
        }
        for ((id, content) in ids) {
            val cv = ContentValues().apply {
                // A note about an empty reply is not part of the chat, and only an error is kept out of later prompts.
                put("status", if (content.isBlank()) MessageStatus.ERROR.name else MessageStatus.INCOMPLETE.name)
                if (content.isBlank()) {
                    put("content", "(Interrupted before output completed.)")
                }
            }
            db.update("messages", cv, "id = ?", arrayOf(id))
        }
        if (ids.isNotEmpty()) {
            recordAuditEvent(
                AuditEvent(
                    id = "aud_recover_$now",
                    category = "RECOVERY",
                    action = "RECOVER_STREAMING_MESSAGES",
                    severity = "WARN",
                    detail = "Marked ${ids.size} interrupted STREAMING message(s) as INCOMPLETE after restart.",
                    createdAtMs = now,
                ),
            )
        }
        ids.size
    }

    fun updateInstalledModelPath(modelId: String, newFilePath: String): ElvynResult<Unit> = dbCall {
        val cv = ContentValues().apply {
            put("file_path", newFilePath)
        }
        db.update("model_installations", cv, "id = ?", arrayOf(modelId))
        Unit
    }

    fun getConversation(id: String): Conversation? =
        db.rawQuery("SELECT * FROM conversations WHERE id = ?", arrayOf(id)).use { c ->
            if (c.moveToFirst()) c.toConversation() else null
        }

    fun deleteConversation(id: String, deleteLinkedMemories: Boolean = false): ElvynResult<Unit> = dbTx {
        if (deleteLinkedMemories) {
            db.execSQL(
                """
                DELETE FROM memories WHERE id IN (
                    SELECT DISTINCT memory_id FROM memory_sources
                    WHERE source_type = 'CONVERSATION_MESSAGE'
                    AND source_id IN (SELECT id FROM messages WHERE conversation_id = ?)
                ) AND pinned = 0
                """.trimIndent(),
                arrayOf(id),
            )
        }
        db.delete("conversations", "id = ?", arrayOf(id))
        Unit
    }

    /** A message with its photos, each as an id of [ChatMessage.attachments] and a JPEG. All of it is stored, or nothing. */
    fun insertWithPhotos(msg: ChatMessage, photos: Map<String, ByteArray>, updateActiveLeaf: Boolean = true): ElvynResult<PersistenceReceipt> = dbTx {
        val receipt = putMessage(msg, updateActiveLeaf)
        for ((id, jpeg) in photos) {
            val cv = ContentValues().apply {
                put("id", id)
                put("message_id", msg.id)
                put("jpeg", jpeg)
                put("created_at_ms", msg.createdAtMs)
            }
            db.insertOrThrow("message_photos", null, cv)
        }
        receipt
    }

    /** The JPEG of a photo, or null when its message is gone. */
    fun getPhoto(id: String): ByteArray? =
        db.rawQuery("SELECT jpeg FROM message_photos WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) c.getBlob(0) else null }

    fun insertMessage(msg: ChatMessage, updateActiveLeaf: Boolean = true): ElvynResult<PersistenceReceipt> =
        dbTx { putMessage(msg, updateActiveLeaf) }

    private fun putMessage(msg: ChatMessage, updateActiveLeaf: Boolean): PersistenceReceipt {
        val cv = ContentValues().apply {
            put("id", msg.id)
            put("conversation_id", msg.conversationId)
            if (msg.projectId != null) put("project_id", msg.projectId) else putNull("project_id")
            if (msg.parentMessageId != null) put("parent_message_id", msg.parentMessageId) else putNull("parent_message_id")
            put("role", msg.role.name)
            put("content", msg.content)
            if (msg.thinkingContent != null) put("thinking_content", msg.thinkingContent) else putNull("thinking_content")
            if (msg.modelId != null) put("model_id", msg.modelId) else putNull("model_id")
            put("status", msg.status.name)
            if (msg.tokenStats != null) put("token_stats_json", json.encodeToString(msg.tokenStats)) else putNull("token_stats_json")
            if (msg.generationDiagnostics != null) put("generation_diagnostics_json", json.encodeToString(msg.generationDiagnostics)) else putNull("generation_diagnostics_json")
            put("attachments_json", json.encodeToString(msg.attachments))
            put("citations_json", json.encodeToString(msg.citations))
            put("memory_receipts_json", json.encodeToString(msg.memoryReceipts))
            put("created_at_ms", msg.createdAtMs)
        }
        upsertById("messages", msg.id, cv)
        if (updateActiveLeaf) {
            val ucv = ContentValues().apply {
                put("active_leaf_message_id", msg.id)
                put("updated_at_ms", clock.nowMs())
            }
            db.update("conversations", ucv, "id = ?", arrayOf(msg.conversationId))
        }
        return PersistenceReceipt("MESSAGE", msg.id, 1, msg.status.name, msg.createdAtMs)
    }

    fun findMessage(id: String): ChatMessage? =
        db.rawQuery("SELECT * FROM messages WHERE id = ?", arrayOf(id)).use { c -> if (c.moveToFirst()) c.toMessage() else null }

    fun listMessages(conversationId: String): List<ChatMessage> =
        db.rawQuery(
            "SELECT * FROM messages WHERE conversation_id = ? ORDER BY created_at_ms ASC",
            arrayOf(conversationId),
        ).use { c -> buildList { while (c.moveToNext()) add(c.toMessage()) } }

    /**
     * Walks the active branch from leafMessageId back to root via parent_message_id.
     */
    fun getActiveBranchMessages(conversationId: String): List<ChatMessage> {
        val all = listMessages(conversationId)
        if (all.isEmpty()) return emptyList()
        val conv = getConversation(conversationId) ?: return all
        val leafId = conv.activeLeafMessageId ?: return all
        val byId = all.associateBy { it.id }
        val chain = mutableListOf<ChatMessage>()
        val seen = mutableSetOf<String>()
        var cursor = byId[leafId]
        while (cursor != null && seen.add(cursor.id)) {
            chain += cursor
            cursor = cursor.parentMessageId?.let { byId[it] }
        }
        return if (chain.isEmpty()) all else chain.reversed()
    }

    /** Null as [projectId] searches every chat, also those of projects. */
    fun searchMessages(query: String, projectId: String?, limit: Int = 20): List<MessageHit> =
        findMessages(ElvynQueries.found(query, "messages"), projectId, limit)

    /** The messages among [near] that belong to the project, or to any chat without one. */
    fun nearMessages(near: List<Near>, projectId: String?, limit: Int): List<MessageHit> = findMessages(ElvynQueries.found(near), projectId, limit)

    private fun findMessages(found: ElvynQueries.Found?, projectId: String?, limit: Int): List<MessageHit> {
        if (found == null) return emptyList()
        val args = (found.args + listOfNotNull(projectId, limit.toString())).toTypedArray()
        return db.rawQuery(found.sql + "\n" + ElvynQueries.searchMessages(inOneProject = projectId != null), args).use { c ->
            buildList { while (c.moveToNext()) add(MessageHit(c.toMessage(), c.nullableString("project_name"))) }
        }
    }

    // --- Persistent Memory (Eight Layers) ---

    fun upsertMemoryWithProvenance(
        memory: MemoryRecord,
        sources: List<MemorySource>,
        reason: String,
        relation: MemoryRelation? = null,
        decision: DecisionRecord? = null,
    ): ElvynResult<PersistenceReceipt> = dbTx { writeMemory(memory, sources, reason, relation, decision) }

    /** Stores every change or none of them. Each pair is a memory and the reason for its new revision. */
    fun upsertMemories(changes: List<Pair<MemoryRecord, String>>): ElvynResult<List<PersistenceReceipt>> = dbTx {
        changes.map { (memory, reason) -> writeMemory(memory, emptyList(), reason, null, null) }
    }

    private fun writeMemory(
        memory: MemoryRecord,
        sources: List<MemorySource>,
        reason: String,
        relation: MemoryRelation?,
        decision: DecisionRecord?,
    ): PersistenceReceipt {
        if (memory.scope == MemoryScope.PROJECT && memory.projectId.isNullOrBlank()) {
            throw IllegalArgumentException("PROJECT scope memory requires non-null projectId")
        }
        if (memory.scope == MemoryScope.GLOBAL && memory.projectId != null) {
            throw IllegalArgumentException("GLOBAL scope memory must have null projectId")
        }
        val cv = ContentValues().apply {
            put("id", memory.id)
            put("layer", memory.layer.name)
            put("scope", memory.scope.name)
            if (memory.projectId != null) put("project_id", memory.projectId) else putNull("project_id")
            put("entity_key", memory.entityKey)
            put("content", memory.content)
            put("status", memory.status.name)
            put("importance", memory.importance)
            put("confidence", memory.confidence)
            put("pinned", if (memory.pinned) 1 else 0)
            put("revision", memory.revision)
            put("observed_at_ms", memory.observedAtMs)
            put("valid_from_ms", memory.validFromMs)
            if (memory.validUntilMs != null) put("valid_until_ms", memory.validUntilMs) else putNull("valid_until_ms")
            if (memory.supersededAtMs != null) put("superseded_at_ms", memory.supersededAtMs) else putNull("superseded_at_ms")
            if (memory.supersededById != null) put("superseded_by_id", memory.supersededById) else putNull("superseded_by_id")
            put("updated_at_ms", memory.updatedAtMs)
        }
        upsertById("memories", memory.id, cv)

        for (src in sources) {
            val scv = ContentValues().apply {
                put("id", src.id)
                put("memory_id", memory.id)
                put("source_type", src.sourceType)
                put("source_id", src.sourceId)
                put("excerpt", src.excerpt.take(1000))
                put("created_at_ms", src.createdAtMs)
            }
            db.insertWithOnConflict("memory_sources", null, scv, SQLiteDatabase.CONFLICT_IGNORE)
        }

        val rcv = ContentValues().apply {
            put("id", "${memory.id}_rev_${memory.revision}")
            put("memory_id", memory.id)
            put("revision", memory.revision)
            put("content", memory.content)
            put("status", memory.status.name)
            put("reason", reason)
            put("created_at_ms", memory.updatedAtMs)
        }
        db.insertWithOnConflict("memory_revisions", null, rcv, SQLiteDatabase.CONFLICT_REPLACE)

        if (relation != null) {
            val relCv = ContentValues().apply {
                put("id", relation.id)
                put("from_memory_id", relation.fromMemoryId)
                put("to_memory_id", relation.toMemoryId)
                put("relation_type", relation.relationType.name)
                put("note", relation.note)
                put("created_at_ms", relation.createdAtMs)
            }
            db.insertWithOnConflict("memory_relations", null, relCv, SQLiteDatabase.CONFLICT_IGNORE)
        }

        if (decision != null) {
            val dcv = ContentValues().apply {
                put("id", decision.id)
                put("memory_id", memory.id)
                if (decision.projectId != null) put("project_id", decision.projectId) else putNull("project_id")
                put("title", decision.title)
                put("choice", decision.choice)
                put("rationale", decision.rationale)
                put("alternatives_json", json.encodeToString(decision.alternatives))
                put("rejected_json", json.encodeToString(decision.rejectedOptions))
                put("open_questions_json", json.encodeToString(decision.openQuestions))
                put("status", decision.status)
                if (decision.supersededById != null) put("superseded_by_id", decision.supersededById) else putNull("superseded_by_id")
                put("decided_at_ms", decision.decidedAtMs)
            }
            db.insertWithOnConflict("decisions", null, dcv, SQLiteDatabase.CONFLICT_REPLACE)
        }

        return PersistenceReceipt("MEMORY", memory.id, memory.revision, memory.status.name, memory.updatedAtMs)
    }

    /**
     * Hard SQL-level isolation for memory retrieval:
     * - If projectId != null: returns project-scoped memories for THAT project ONLY, plus GLOBAL identity/procedural if allowed.
     * - If projectId == null: returns GLOBAL memories ONLY (never leaks project memories).
     */
    fun searchMemoriesScoped(
        query: String,
        projectId: String?,
        includeGlobalIdentity: Boolean = true,
        limit: Int = 12,
    ): List<MemoryRetrievalHit> = findMemories(ElvynQueries.found(query, "memories"), "FTS5", projectId, includeGlobalIdentity, limit)

    fun nearMemories(near: List<Near>, projectId: String?, includeGlobalIdentity: Boolean, limit: Int): List<MemoryRetrievalHit> =
        findMemories(ElvynQueries.found(near), "MEANING", projectId, includeGlobalIdentity, limit)

    private fun findMemories(found: ElvynQueries.Found?, how: String, projectId: String?, includeGlobalIdentity: Boolean, limit: Int): List<MemoryRetrievalHit> {
        if (found == null) return emptyList()

        val (scopeClause, scopeArgs) = if (projectId != null) {
            if (includeGlobalIdentity) {
                "((m.scope = 'PROJECT' AND m.project_id = ?) OR (m.scope = 'GLOBAL' AND m.layer IN ('IDENTITY','SEMANTIC','PROCEDURAL')))" to arrayOf(projectId)
            } else {
                "(m.scope = 'PROJECT' AND m.project_id = ?)" to arrayOf(projectId)
            }
        } else {
            "(m.scope = 'GLOBAL')" to emptyArray()
        }

        val sql = """
            ${found.sql}
            SELECT m.*, f.score AS fts_score
            FROM found f
            JOIN memories m ON m.rowid = f.id
            WHERE m.status = 'COMMITTED'
              AND (m.valid_until_ms IS NULL OR m.valid_until_ms > ?)
              AND $scopeClause
            ORDER BY (m.pinned * 5.0 + m.importance * 2.0 + f.score) DESC
            LIMIT ?
        """.trimIndent()

        val args = found.args.toTypedArray() + arrayOf(clock.nowMs().toString()) + scopeArgs + arrayOf(limit.toString())
        val scores = mutableListOf<Double>()
        val records = db.rawQuery(sql, args).use { c ->
            c.toMemories { scores += c.getDouble(c.getColumnIndexOrThrow("fts_score")) }
        }
        return records.mapIndexed { i, record -> MemoryRetrievalHit(record, scores[i], how) }
    }

    fun listPinnedIdentityMemories(): List<MemoryRecord> =
        db.rawQuery(
            "SELECT * FROM memories WHERE scope = 'GLOBAL' AND layer = 'IDENTITY' AND status = 'COMMITTED' AND pinned = 1 AND (valid_until_ms IS NULL OR valid_until_ms > ?) ORDER BY importance DESC, updated_at_ms DESC",
            arrayOf(clock.nowMs().toString()),
        ).use { c -> c.toMemories() }

    fun listMemories(
        layer: MemoryLayer? = null,
        status: MemoryStatus? = null,
        projectId: String? = null,
        filterByProject: Boolean = false,
        includeDeleted: Boolean = false,
    ): List<MemoryRecord> {
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (!includeDeleted) clauses += "status != 'DELETED'"
        if (layer != null) {
            clauses += "layer = ?"
            args += layer.name
        }
        if (status != null) {
            clauses += "status = ?"
            args += status.name
        }
        if (filterByProject) {
            if (projectId != null) {
                clauses += "project_id = ?"
                args += projectId
            } else {
                clauses += "scope = 'GLOBAL'"
            }
        }
        val where = if (clauses.isEmpty()) "" else "WHERE " + clauses.joinToString(" AND ")
        return db.rawQuery("SELECT * FROM memories $where ORDER BY pinned DESC, updated_at_ms DESC", args.toTypedArray()).use { c -> c.toMemories() }
    }

    fun getMemory(id: String): MemoryRecord? =
        db.rawQuery("SELECT * FROM memories WHERE id = ?", arrayOf(id)).use { c ->
            c.toMemories().firstOrNull()
        }

    fun findActiveMemoriesByEntityKey(entityKey: String, scope: MemoryScope, projectId: String?): List<MemoryRecord> {
        val (sql, args) = if (scope == MemoryScope.PROJECT && projectId != null) {
            "SELECT * FROM memories WHERE entity_key = ? AND scope = 'PROJECT' AND project_id = ? AND status IN ('COMMITTED','PENDING_REVIEW')" to arrayOf(entityKey, projectId)
        } else {
            "SELECT * FROM memories WHERE entity_key = ? AND scope = 'GLOBAL' AND status IN ('COMMITTED','PENDING_REVIEW')" to arrayOf(entityKey)
        }
        return db.rawQuery(sql, args).use { c -> c.toMemories() }
    }

    fun listMemoryRevisions(memoryId: String): List<MemoryRevision> =
        db.rawQuery("SELECT * FROM memory_revisions WHERE memory_id = ? ORDER BY revision DESC", arrayOf(memoryId)).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        MemoryRevision(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            memoryId = c.getString(c.getColumnIndexOrThrow("memory_id")),
                            revision = c.getInt(c.getColumnIndexOrThrow("revision")),
                            content = c.getString(c.getColumnIndexOrThrow("content")),
                            status = MemoryStatus.valueOf(c.getString(c.getColumnIndexOrThrow("status"))),
                            reason = c.getString(c.getColumnIndexOrThrow("reason")),
                            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                        ),
                    )
                }
            }
        }

    fun deleteMemoryHard(memoryId: String): ElvynResult<PersistenceReceipt> = dbTx {
        val now = clock.nowMs()
        db.delete("memories", "id = ?", arrayOf(memoryId))
        PersistenceReceipt("MEMORY", memoryId, 0, "DELETED", now)
    }

    /** Deletes every record or, if one is missing, none of them. Sources, revisions and search rows go with them. */
    fun deleteMemoriesHard(memoryIds: List<String>): ElvynResult<List<PersistenceReceipt>> = dbTx {
        val now = clock.nowMs()
        memoryIds.map { id ->
            if (db.delete("memories", "id = ?", arrayOf(id)) == 0) error("Memory not found: $id. Nothing was deleted.")
            PersistenceReceipt("MEMORY", id, 0, "DELETED", now)
        }
    }

    fun listDecisionsForProject(projectId: String?): List<DecisionRecord> {
        val (sql, args) = if (projectId != null) {
            "SELECT * FROM decisions WHERE project_id = ? ORDER BY decided_at_ms DESC" to arrayOf(projectId)
        } else {
            "SELECT * FROM decisions WHERE project_id IS NULL ORDER BY decided_at_ms DESC" to emptyArray()
        }
        return db.rawQuery(sql, args).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        DecisionRecord(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            memoryId = c.getString(c.getColumnIndexOrThrow("memory_id")),
                            projectId = c.nullableString("project_id"),
                            title = c.getString(c.getColumnIndexOrThrow("title")),
                            choice = c.getString(c.getColumnIndexOrThrow("choice")),
                            rationale = c.getString(c.getColumnIndexOrThrow("rationale")),
                            alternatives = decodeList(c.getString(c.getColumnIndexOrThrow("alternatives_json"))),
                            rejectedOptions = decodeList(c.getString(c.getColumnIndexOrThrow("rejected_json"))),
                            openQuestions = decodeList(c.getString(c.getColumnIndexOrThrow("open_questions_json"))),
                            status = c.getString(c.getColumnIndexOrThrow("status")),
                            supersededById = c.nullableString("superseded_by_id"),
                            decidedAtMs = c.getLong(c.getColumnIndexOrThrow("decided_at_ms")),
                        ),
                    )
                }
            }
        }
    }

    fun enqueueMemoryExtraction(task: MemoryExtractionTask): ElvynResult<Unit> = dbCall {
        val cv = ContentValues().apply {
            put("id", task.id)
            put("conversation_id", task.conversationId)
            put("message_id", task.messageId)
            if (task.projectId != null) put("project_id", task.projectId) else putNull("project_id")
            put("status", task.status.name)
            put("attempts", task.attempts)
            if (task.lastError != null) put("last_error", task.lastError) else putNull("last_error")
            put("created_at_ms", task.createdAtMs)
            put("updated_at_ms", task.updatedAtMs)
        }
        db.insertWithOnConflict("memory_extraction_queue", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun listQueuedExtractions(limit: Int = 20): List<MemoryExtractionTask> =
        db.rawQuery(
            "SELECT * FROM memory_extraction_queue WHERE status = 'QUEUED' ORDER BY created_at_ms ASC LIMIT ?",
            arrayOf(limit.toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        MemoryExtractionTask(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            conversationId = c.getString(c.getColumnIndexOrThrow("conversation_id")),
                            messageId = c.getString(c.getColumnIndexOrThrow("message_id")),
                            projectId = c.nullableString("project_id"),
                            status = ExtractionStatus.valueOf(c.getString(c.getColumnIndexOrThrow("status"))),
                            attempts = c.getInt(c.getColumnIndexOrThrow("attempts")),
                            lastError = c.nullableString("last_error"),
                            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                            updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms")),
                        ),
                    )
                }
            }
        }

    fun updateExtractionStatus(id: String, status: ExtractionStatus, error: String? = null) {
        val cv = ContentValues().apply {
            put("status", status.name)
            if (error != null) put("last_error", error) else putNull("last_error")
            put("updated_at_ms", clock.nowMs())
        }
        db.update("memory_extraction_queue", cv, "id = ?", arrayOf(id))
    }

    // --- Documents & Chunks ---

    fun insertDocumentWithChunks(doc: DocumentRecord, chunks: List<DocumentChunk>): ElvynResult<PersistenceReceipt> = dbTx {
        val cv = ContentValues().apply {
            put("id", doc.id)
            if (doc.projectId != null) put("project_id", doc.projectId) else putNull("project_id")
            put("display_name", doc.displayName)
            put("mime_type", doc.mimeType)
            put("extension", doc.extension)
            put("size_bytes", doc.sizeBytes)
            put("sha256", doc.sha256)
            put("parser_name", doc.parserName)
            put("parse_status", doc.parseStatus.name)
            put("parse_message", doc.parseMessage)
            put("page_count", doc.pageCount)
            put("chunk_count", chunks.size)
            put("imported_at_ms", doc.importedAtMs)
        }
        upsertById("documents", doc.id, cv)

        for (ch in chunks) {
            val ccv = ContentValues().apply {
                put("id", ch.id)
                put("document_id", doc.id)
                if (ch.projectId != null) put("project_id", ch.projectId) else putNull("project_id")
                put("chunk_index", ch.chunkIndex)
                if (ch.pageNumber != null) put("page_number", ch.pageNumber) else putNull("page_number")
                if (ch.sectionTitle != null) put("section_title", ch.sectionTitle) else putNull("section_title")
                put("char_offset", ch.charOffset)
                put("content", ch.content)
            }
            db.insertOrThrow("document_chunks", null, ccv)
        }
        PersistenceReceipt("DOCUMENT", doc.id, 1, doc.parseStatus.name, doc.importedAtMs)
    }

    fun listDocuments(projectId: String? = null, filterByProject: Boolean = false): List<DocumentRecord> {
        val (sql, args) = when {
            filterByProject && projectId != null ->
                "SELECT * FROM documents WHERE project_id = ? ORDER BY imported_at_ms DESC" to arrayOf(projectId)
            filterByProject && projectId == null ->
                "SELECT * FROM documents WHERE project_id IS NULL ORDER BY imported_at_ms DESC" to emptyArray()
            else ->
                "SELECT * FROM documents ORDER BY imported_at_ms DESC" to emptyArray()
        }
        return db.rawQuery(sql, args).use { c -> buildList { while (c.moveToNext()) add(c.toDocument()) } }
    }

    fun searchDocumentChunksScoped(query: String, projectId: String?, limit: Int = 6): List<DocumentCitation> =
        findDocumentChunks(ElvynQueries.found(query, "document_chunks"), projectId, limit)

    fun nearDocumentChunks(near: List<Near>, projectId: String?, limit: Int): List<DocumentCitation> =
        findDocumentChunks(ElvynQueries.found(near), projectId, limit)

    private fun findDocumentChunks(found: ElvynQueries.Found?, projectId: String?, limit: Int): List<DocumentCitation> {
        if (found == null) return emptyList()
        val sql = """
            ${found.sql}
            SELECT c.id AS chunk_id, c.document_id, c.page_number, c.section_title, c.content, d.display_name, f.score
            FROM found f
            JOIN document_chunks c ON c.rowid = f.id
            JOIN documents d ON d.id = c.document_id
            WHERE c.project_id ${if (projectId != null) "= ?" else "IS NULL"}
            ORDER BY f.score DESC
            LIMIT ?
        """.trimIndent()
        val args = (found.args + listOfNotNull(projectId, limit.toString())).toTypedArray()
        return db.rawQuery(sql, args).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        DocumentCitation(
                            documentId = c.getString(c.getColumnIndexOrThrow("document_id")),
                            documentName = c.getString(c.getColumnIndexOrThrow("display_name")),
                            chunkId = c.getString(c.getColumnIndexOrThrow("chunk_id")),
                            pageNumber = if (c.isNull(c.getColumnIndexOrThrow("page_number"))) null else c.getInt(c.getColumnIndexOrThrow("page_number")),
                            sectionTitle = c.nullableString("section_title"),
                            excerpt = c.getString(c.getColumnIndexOrThrow("content")).take(450),
                            score = c.getDouble(c.getColumnIndexOrThrow("score")),
                        ),
                    )
                }
            }
        }
    }

    fun deleteDocument(documentId: String): ElvynResult<Unit> = dbCall {
        db.delete("documents", "id = ?", arrayOf(documentId))
    }

    // --- Search by meaning ---

    fun unreadMeanings(limit: Int): List<MeaningText> = buildList {
        for (kind in ElvynQueries.MEANING_TABLES) {
            if (size >= limit) break
            db.rawQuery(ElvynQueries.unreadMeanings(kind), arrayOf((limit - size).toString())).use { c ->
                while (c.moveToNext()) add(MeaningText(kind, c.getLong(0), c.getString(1)))
            }
        }
    }

    fun putMeanings(texts: List<Pair<MeaningText, ByteArray>>): ElvynResult<Unit> = dbTx {
        for ((text, vector) in texts) db.execSQL(ElvynQueries.putMeaning(text.kind), arrayOf<Any>(vector, text.rowId, text.content))
    }

    fun forEachMeaning(kind: String, use: (rowId: Long, vector: ByteArray) -> Unit) =
        db.rawQuery("SELECT row_id, vector FROM meanings WHERE kind = ?", arrayOf(kind)).use { c -> while (c.moveToNext()) use(c.getLong(0), c.getBlob(1)) }

    fun clearMeanings(): ElvynResult<Unit> = dbCall { db.execSQL("DELETE FROM meanings") }

    // --- Questions for the night ---

    fun putNightQuestion(q: NightQuestion): ElvynResult<Unit> = dbCall {
        db.execSQL(
            "INSERT INTO night_questions(message_id, model_id, read_all, notes, chunks_read, tries, created_at_ms) VALUES (?,?,?,?,?,?,?) " +
                "ON CONFLICT(message_id) DO UPDATE SET model_id = excluded.model_id, read_all = excluded.read_all, notes = excluded.notes, chunks_read = excluded.chunks_read, tries = excluded.tries",
            arrayOf<Any>(q.messageId, q.modelId, if (q.readAll) 1 else 0, q.notes, q.chunksRead, q.tries, clock.nowMs()),
        )
    }

    /** Oldest first. */
    fun listNightQuestions(): List<NightQuestion> = db.rawQuery("SELECT * FROM night_questions ORDER BY created_at_ms, message_id", emptyArray()).use { c ->
        buildList {
            while (c.moveToNext()) add(
                NightQuestion(
                    messageId = c.getString(c.getColumnIndexOrThrow("message_id")),
                    modelId = c.getString(c.getColumnIndexOrThrow("model_id")),
                    readAll = c.getInt(c.getColumnIndexOrThrow("read_all")) == 1,
                    notes = c.getString(c.getColumnIndexOrThrow("notes")),
                    chunksRead = c.getInt(c.getColumnIndexOrThrow("chunks_read")),
                    tries = c.getInt(c.getColumnIndexOrThrow("tries")),
                ),
            )
        }
    }

    fun deleteNightQuestion(messageId: String): ElvynResult<Unit> = dbCall { db.delete("night_questions", "message_id = ?", arrayOf(messageId)) }

    /** Every part of every document of the project, or of those without one, in reading order. */
    fun documentParts(projectId: String?, skip: Int, limit: Int): List<Pair<String, String>> = db.rawQuery(
        "SELECT d.display_name, c.content FROM document_chunks c JOIN documents d ON d.id = c.document_id " +
            "WHERE c.project_id ${if (projectId != null) "= ?" else "IS NULL"} ORDER BY d.imported_at_ms, d.id, c.chunk_index LIMIT ? OFFSET ?",
        listOfNotNull(projectId, limit.toString(), skip.toString()).toTypedArray(),
    ).use { c -> buildList { while (c.moveToNext()) add(c.getString(0) to c.getString(1)) } }

    // --- Models ---

    fun upsertInstalledModel(model: InstalledModel): ElvynResult<PersistenceReceipt> = dbCall {
        val cv = ContentValues().apply {
            put("id", model.id)
            if (model.catalogId != null) put("catalog_id", model.catalogId) else putNull("catalog_id")
            put("display_name", model.displayName)
            put("publisher", model.publisher)
            put("source_label", model.sourceLabel)
            put("file_path", model.filePath)
            put("file_size_bytes", model.fileSizeBytes)
            if (model.sha256 != null) put("sha256", model.sha256) else putNull("sha256")
            if (model.expectedSha256 != null) put("expected_sha256", model.expectedSha256) else putNull("expected_sha256")
            put("license", model.license)
            put("verification_state", model.verificationState.name)
            put("verification_note", model.verificationNote)
            if (model.metadata != null) put("metadata_json", json.encodeToString(model.metadata)) else putNull("metadata_json")
            put("installed_at_ms", model.installedAtMs)
            if (model.lastUsedAtMs != null) put("last_used_at_ms", model.lastUsedAtMs) else putNull("last_used_at_ms")
            put("is_active", if (model.isActive) 1 else 0)
        }
        upsertById("model_installations", model.id, cv)
        PersistenceReceipt("MODEL", model.id, 1, model.verificationState.name, clock.nowMs())
    }

    fun setActiveModel(modelId: String?): ElvynResult<Unit> = dbTx {
        db.execSQL("UPDATE model_installations SET is_active = 0")
        if (modelId != null) {
            val cv = ContentValues().apply {
                put("is_active", 1)
                put("last_used_at_ms", clock.nowMs())
            }
            db.update("model_installations", cv, "id = ?", arrayOf(modelId))
        }
    }

    fun listInstalledModels(): List<InstalledModel> =
        db.rawQuery("SELECT * FROM model_installations ORDER BY is_active DESC, installed_at_ms DESC", emptyArray()).use { c ->
            buildList { while (c.moveToNext()) add(c.toInstalledModel()) }
        }

    fun deleteInstalledModel(modelId: String): ElvynResult<Unit> = dbCall {
        db.delete("model_installations", "id = ?", arrayOf(modelId))
    }

    // --- Skills ---

    fun upsertSkill(detail: SkillDetail) {
        dbTx {
            val now = clock.nowMs()
            val scv = ContentValues().apply {
                put("id", detail.manifest.id)
                put("name", detail.manifest.name)
                put("summary", detail.manifest.summary)
                put("trigger_keywords_json", json.encodeToString(detail.manifest.triggerKeywords))
                put("version", detail.manifest.version)
                put("enabled", if (detail.manifest.enabled) 1 else 0)
                put("updated_at_ms", now)
            }
            upsertById("skills", detail.manifest.id, scv)
            val vcv = ContentValues().apply {
                put("id", "${detail.manifest.id}_v${detail.manifest.version}")
                put("skill_id", detail.manifest.id)
                put("version", detail.manifest.version)
                put("instructions", detail.instructions)
                put("allowed_tools_json", json.encodeToString(detail.allowedTools))
                put("created_at_ms", now)
            }
            db.insertWithOnConflict("skill_versions", null, vcv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    fun listSkillManifests(): List<SkillManifest> =
        db.rawQuery("SELECT * FROM skills ORDER BY name ASC", emptyArray()).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        SkillManifest(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            name = c.getString(c.getColumnIndexOrThrow("name")),
                            summary = c.getString(c.getColumnIndexOrThrow("summary")),
                            triggerKeywords = decodeList(c.getString(c.getColumnIndexOrThrow("trigger_keywords_json"))),
                            version = c.getInt(c.getColumnIndexOrThrow("version")),
                            enabled = c.getInt(c.getColumnIndexOrThrow("enabled")) == 1,
                        ),
                    )
                }
            }
        }

    // --- Agent Tasks, Approvals & Idempotent Action Receipts ---

    fun upsertAgentTask(task: AgentTask) {
        val cv = ContentValues().apply {
            put("id", task.id)
            if (task.projectId != null) put("project_id", task.projectId) else putNull("project_id")
            if (task.conversationId != null) put("conversation_id", task.conversationId) else putNull("conversation_id")
            put("goal", task.goal)
            put("state", task.state.name)
            put("current_step_index", task.currentStepIndex)
            if (task.errorMessage != null) put("error_message", task.errorMessage) else putNull("error_message")
            put("created_at_ms", task.createdAtMs)
            put("updated_at_ms", task.updatedAtMs)
        }
        upsertById("agent_tasks", task.id, cv)
    }

    fun listAgentTasks(): List<AgentTask> =
        db.rawQuery("SELECT * FROM agent_tasks ORDER BY updated_at_ms DESC", emptyArray()).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        AgentTask(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            projectId = c.nullableString("project_id"),
                            conversationId = c.nullableString("conversation_id"),
                            goal = c.getString(c.getColumnIndexOrThrow("goal")),
                            state = AgentTaskState.valueOf(c.getString(c.getColumnIndexOrThrow("state"))),
                            currentStepIndex = c.getInt(c.getColumnIndexOrThrow("current_step_index")),
                            errorMessage = c.nullableString("error_message"),
                            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                            updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms")),
                        ),
                    )
                }
            }
        }

    fun getAgentTask(taskId: String): AgentTask? =
        db.rawQuery("SELECT * FROM agent_tasks WHERE id = ?", arrayOf(taskId)).use { c ->
            if (!c.moveToFirst()) null else AgentTask(
                id = c.getString(c.getColumnIndexOrThrow("id")),
                projectId = c.nullableString("project_id"),
                conversationId = c.nullableString("conversation_id"),
                goal = c.getString(c.getColumnIndexOrThrow("goal")),
                state = AgentTaskState.valueOf(c.getString(c.getColumnIndexOrThrow("state"))),
                currentStepIndex = c.getInt(c.getColumnIndexOrThrow("current_step_index")),
                errorMessage = c.nullableString("error_message"),
                createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms")),
            )
        }

    fun upsertAgentStep(step: AgentStep, argumentsJson: String = "{}") {
        val cv = ContentValues().apply {
            put("id", step.id)
            put("task_id", step.taskId)
            put("step_index", step.stepIndex)
            put("title", step.title)
            if (step.toolName != null) put("tool_name", step.toolName) else putNull("tool_name")
            put("arguments_json", argumentsJson)
            put("idempotency_key", step.idempotencyKey)
            put("status", step.status)
            if (step.outputSummary != null) put("output_summary", step.outputSummary) else putNull("output_summary")
            if (step.receiptId != null) put("receipt_id", step.receiptId) else putNull("receipt_id")
            put("updated_at_ms", step.updatedAtMs)
        }
        upsertById("agent_steps", step.id, cv)
    }

    fun listAgentSteps(taskId: String): List<AgentStep> =
        db.rawQuery("SELECT * FROM agent_steps WHERE task_id = ? ORDER BY step_index ASC", arrayOf(taskId)).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        AgentStep(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            taskId = c.getString(c.getColumnIndexOrThrow("task_id")),
                            stepIndex = c.getInt(c.getColumnIndexOrThrow("step_index")),
                            title = c.getString(c.getColumnIndexOrThrow("title")),
                            toolName = c.nullableString("tool_name"),
                            idempotencyKey = c.getString(c.getColumnIndexOrThrow("idempotency_key")),
                            status = c.getString(c.getColumnIndexOrThrow("status")),
                            outputSummary = c.nullableString("output_summary"),
                            receiptId = c.nullableString("receipt_id"),
                            updatedAtMs = c.getLong(c.getColumnIndexOrThrow("updated_at_ms")),
                        ),
                    )
                }
            }
        }

    fun upsertApproval(req: ApprovalRequest) {
        val cv = ContentValues().apply {
            put("id", req.id)
            if (req.taskId != null) put("task_id", req.taskId) else putNull("task_id")
            put("tool_name", req.toolName)
            put("risk_tier", req.riskTier.name)
            put("summary", req.summary)
            put("arguments_json", req.argumentsJson)
            put("idempotency_key", req.idempotencyKey)
            put("status", req.status.name)
            put("created_at_ms", req.createdAtMs)
            if (req.projectId != null) put("project_id", req.projectId) else putNull("project_id")
            if (req.decidedAtMs != null) put("decided_at_ms", req.decidedAtMs) else putNull("decided_at_ms")
        }
        db.insertWithOnConflict("approval_requests", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /** Records the owner's answer once. False when the request was already answered or has expired. */
    fun decideApproval(id: String, status: ApprovalStatus, decidedAtMs: Long): Boolean {
        val cv = ContentValues().apply {
            put("status", status.name)
            put("decided_at_ms", decidedAtMs)
        }
        return db.update("approval_requests", cv, "id = ? AND status = 'PENDING'", arrayOf(id)) == 1
    }

    fun listApprovals(status: ApprovalStatus? = null): List<ApprovalRequest> {
        val (sql, args) = if (status != null) {
            "SELECT * FROM approval_requests WHERE status = ? ORDER BY created_at_ms DESC" to arrayOf(status.name)
        } else {
            "SELECT * FROM approval_requests ORDER BY created_at_ms DESC" to emptyArray()
        }
        return db.rawQuery(sql, args).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        ApprovalRequest(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            taskId = c.nullableString("task_id"),
                            toolName = c.getString(c.getColumnIndexOrThrow("tool_name")),
                            riskTier = RiskTier.valueOf(c.getString(c.getColumnIndexOrThrow("risk_tier"))),
                            summary = c.getString(c.getColumnIndexOrThrow("summary")),
                            argumentsJson = c.getString(c.getColumnIndexOrThrow("arguments_json")),
                            idempotencyKey = c.getString(c.getColumnIndexOrThrow("idempotency_key")),
                            status = ApprovalStatus.valueOf(c.getString(c.getColumnIndexOrThrow("status"))),
                            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                            decidedAtMs = if (c.isNull(c.getColumnIndexOrThrow("decided_at_ms"))) null else c.getLong(c.getColumnIndexOrThrow("decided_at_ms")),
                            projectId = c.nullableString("project_id"),
                        ),
                    )
                }
            }
        }
    }

    fun findReceiptByIdempotencyKey(key: String): ActionReceipt? =
        db.rawQuery("SELECT * FROM action_receipts WHERE idempotency_key = ?", arrayOf(key)).use { c ->
            if (!c.moveToFirst()) return null
            ActionReceipt(
                id = c.getString(c.getColumnIndexOrThrow("id")),
                idempotencyKey = c.getString(c.getColumnIndexOrThrow("idempotency_key")),
                toolName = c.getString(c.getColumnIndexOrThrow("tool_name")),
                riskTier = RiskTier.valueOf(c.getString(c.getColumnIndexOrThrow("risk_tier"))),
                summary = c.getString(c.getColumnIndexOrThrow("summary")),
                resultJson = c.getString(c.getColumnIndexOrThrow("result_json")),
                undoPayloadJson = c.nullableString("undo_payload_json"),
                executedAtMs = c.getLong(c.getColumnIndexOrThrow("executed_at_ms")),
            )
        }

    fun insertActionReceipt(receipt: ActionReceipt) {
        val cv = ContentValues().apply {
            put("id", receipt.id)
            put("idempotency_key", receipt.idempotencyKey)
            put("tool_name", receipt.toolName)
            put("risk_tier", receipt.riskTier.name)
            put("summary", receipt.summary)
            put("result_json", receipt.resultJson)
            if (receipt.undoPayloadJson != null) put("undo_payload_json", receipt.undoPayloadJson) else putNull("undo_payload_json")
            put("executed_at_ms", receipt.executedAtMs)
        }
        db.insertWithOnConflict("action_receipts", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun listActionReceipts(limit: Int = 50): List<ActionReceipt> =
        db.rawQuery("SELECT * FROM action_receipts ORDER BY executed_at_ms DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        ActionReceipt(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            idempotencyKey = c.getString(c.getColumnIndexOrThrow("idempotency_key")),
                            toolName = c.getString(c.getColumnIndexOrThrow("tool_name")),
                            riskTier = RiskTier.valueOf(c.getString(c.getColumnIndexOrThrow("risk_tier"))),
                            summary = c.getString(c.getColumnIndexOrThrow("summary")),
                            resultJson = c.getString(c.getColumnIndexOrThrow("result_json")),
                            undoPayloadJson = c.nullableString("undo_payload_json"),
                            executedAtMs = c.getLong(c.getColumnIndexOrThrow("executed_at_ms")),
                        ),
                    )
                }
            }
        }

    // --- Audit ---

    fun recordAuditEvent(event: AuditEvent) {
        val cv = ContentValues().apply {
            put("id", event.id)
            put("category", event.category)
            put("action", event.action)
            put("severity", event.severity)
            put("detail", event.detail.take(1000))
            put("created_at_ms", event.createdAtMs)
        }
        db.insertWithOnConflict("audit_events", null, cv, SQLiteDatabase.CONFLICT_IGNORE)
    }

    fun listAuditEvents(limit: Int = 50): List<AuditEvent> =
        db.rawQuery("SELECT * FROM audit_events ORDER BY created_at_ms DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(
                        AuditEvent(
                            id = c.getString(c.getColumnIndexOrThrow("id")),
                            category = c.getString(c.getColumnIndexOrThrow("category")),
                            action = c.getString(c.getColumnIndexOrThrow("action")),
                            severity = c.getString(c.getColumnIndexOrThrow("severity")),
                            detail = c.getString(c.getColumnIndexOrThrow("detail")),
                            createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                        ),
                    )
                }
            }
        }

    // --- Helpers ---

    /** Reads every row, then all their sources together instead of one query per memory. */
    private fun Cursor.toMemories(onRow: () -> Unit = {}): List<MemoryRecord> {
        val records = buildList {
            while (moveToNext()) {
                add(toMemory(emptyList()))
                onRow()
            }
        }
        val sources = loadSources(records.map { it.id })
        return records.map { it.copy(sources = sources[it.id].orEmpty()) }
    }

    private fun loadSources(memoryIds: List<String>): Map<String, List<MemorySource>> =
        memoryIds.chunked(MAX_QUERY_ARGUMENTS).flatMap { ids ->
            val marks = ids.joinToString(",") { "?" }
            db.rawQuery("SELECT * FROM memory_sources WHERE memory_id IN ($marks) ORDER BY rowid", ids.toTypedArray()).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(
                            MemorySource(
                                id = c.getString(c.getColumnIndexOrThrow("id")),
                                memoryId = c.getString(c.getColumnIndexOrThrow("memory_id")),
                                sourceType = c.getString(c.getColumnIndexOrThrow("source_type")),
                                sourceId = c.getString(c.getColumnIndexOrThrow("source_id")),
                                excerpt = c.getString(c.getColumnIndexOrThrow("excerpt")),
                                createdAtMs = c.getLong(c.getColumnIndexOrThrow("created_at_ms")),
                            ),
                        )
                    }
                }
            }
        }.groupBy { it.memoryId }

    private fun Cursor.nullableString(col: String): String? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getString(idx)
    }

    private fun Cursor.nullableLong(col: String): Long? {
        val idx = getColumnIndexOrThrow(col)
        return if (isNull(idx)) null else getLong(idx)
    }

    private fun decodeList(raw: String): List<String> = try {
        json.decodeFromString(raw)
    } catch (_: Exception) {
        emptyList()
    }

    private fun Cursor.toProject() = Project(
        id = getString(getColumnIndexOrThrow("id")),
        name = getString(getColumnIndexOrThrow("name")),
        description = getString(getColumnIndexOrThrow("description")),
        instructions = getString(getColumnIndexOrThrow("instructions")),
        createdAtMs = getLong(getColumnIndexOrThrow("created_at_ms")),
        updatedAtMs = getLong(getColumnIndexOrThrow("updated_at_ms")),
        archived = getInt(getColumnIndexOrThrow("archived")) == 1,
    )

    private fun Cursor.toConversation() = Conversation(
        id = getString(getColumnIndexOrThrow("id")),
        projectId = nullableString("project_id"),
        title = getString(getColumnIndexOrThrow("title")),
        modelId = nullableString("model_id"),
        generationSettings = try {
            json.decodeFromString(getString(getColumnIndexOrThrow("generation_settings_json")))
        } catch (_: Exception) {
            GenerationSettings()
        },
        activeLeafMessageId = nullableString("active_leaf_message_id"),
        rollingSummary = nullableString("rolling_summary"),
        createdAtMs = getLong(getColumnIndexOrThrow("created_at_ms")),
        updatedAtMs = getLong(getColumnIndexOrThrow("updated_at_ms")),
        archived = getInt(getColumnIndexOrThrow("archived")) == 1,
    )

    private fun Cursor.toMessage() = ChatMessage(
        id = getString(getColumnIndexOrThrow("id")),
        conversationId = getString(getColumnIndexOrThrow("conversation_id")),
        projectId = nullableString("project_id"),
        parentMessageId = nullableString("parent_message_id"),
        role = MessageRole.valueOf(getString(getColumnIndexOrThrow("role"))),
        content = getString(getColumnIndexOrThrow("content")),
        thinkingContent = nullableString("thinking_content"),
        modelId = nullableString("model_id"),
        status = MessageStatus.valueOf(getString(getColumnIndexOrThrow("status"))),
        tokenStats = nullableString("token_stats_json")?.let { try { json.decodeFromString<TokenStats>(it) } catch (_: Exception) { null } },
        generationDiagnostics = nullableString("generation_diagnostics_json")?.let { try { json.decodeFromString<com.elvyn.core.common.GenerationDiagnostics>(it) } catch (_: Exception) { null } },
        attachments = try { json.decodeFromString<List<MessageAttachment>>(getString(getColumnIndexOrThrow("attachments_json"))) } catch (_: Exception) { emptyList() },
        citations = try { json.decodeFromString<List<DocumentCitation>>(getString(getColumnIndexOrThrow("citations_json"))) } catch (_: Exception) { emptyList() },
        memoryReceipts = try { json.decodeFromString<List<PersistenceReceipt>>(getString(getColumnIndexOrThrow("memory_receipts_json"))) } catch (_: Exception) { emptyList() },
        createdAtMs = getLong(getColumnIndexOrThrow("created_at_ms")),
    )

    private fun Cursor.toMemory(sources: List<MemorySource>) = MemoryRecord(
        id = getString(getColumnIndexOrThrow("id")),
        layer = MemoryLayer.valueOf(getString(getColumnIndexOrThrow("layer"))),
        scope = MemoryScope.valueOf(getString(getColumnIndexOrThrow("scope"))),
        projectId = nullableString("project_id"),
        entityKey = getString(getColumnIndexOrThrow("entity_key")),
        content = getString(getColumnIndexOrThrow("content")),
        status = MemoryStatus.valueOf(getString(getColumnIndexOrThrow("status"))),
        importance = getFloat(getColumnIndexOrThrow("importance")),
        confidence = getFloat(getColumnIndexOrThrow("confidence")),
        pinned = getInt(getColumnIndexOrThrow("pinned")) == 1,
        revision = getInt(getColumnIndexOrThrow("revision")),
        observedAtMs = getLong(getColumnIndexOrThrow("observed_at_ms")),
        validFromMs = getLong(getColumnIndexOrThrow("valid_from_ms")),
        validUntilMs = nullableLong("valid_until_ms"),
        supersededAtMs = nullableLong("superseded_at_ms"),
        supersededById = nullableString("superseded_by_id"),
        updatedAtMs = getLong(getColumnIndexOrThrow("updated_at_ms")),
        sources = sources,
    )

    private fun Cursor.toDocument() = DocumentRecord(
        id = getString(getColumnIndexOrThrow("id")),
        projectId = nullableString("project_id"),
        displayName = getString(getColumnIndexOrThrow("display_name")),
        mimeType = getString(getColumnIndexOrThrow("mime_type")),
        extension = getString(getColumnIndexOrThrow("extension")),
        sizeBytes = getLong(getColumnIndexOrThrow("size_bytes")),
        sha256 = getString(getColumnIndexOrThrow("sha256")),
        parserName = getString(getColumnIndexOrThrow("parser_name")),
        parseStatus = DocumentParseStatus.valueOf(getString(getColumnIndexOrThrow("parse_status"))),
        parseMessage = getString(getColumnIndexOrThrow("parse_message")),
        pageCount = getInt(getColumnIndexOrThrow("page_count")),
        chunkCount = getInt(getColumnIndexOrThrow("chunk_count")),
        importedAtMs = getLong(getColumnIndexOrThrow("imported_at_ms")),
    )

    private fun Cursor.toInstalledModel() = InstalledModel(
        id = getString(getColumnIndexOrThrow("id")),
        catalogId = nullableString("catalog_id"),
        displayName = getString(getColumnIndexOrThrow("display_name")),
        publisher = getString(getColumnIndexOrThrow("publisher")),
        sourceLabel = getString(getColumnIndexOrThrow("source_label")),
        filePath = getString(getColumnIndexOrThrow("file_path")),
        fileSizeBytes = getLong(getColumnIndexOrThrow("file_size_bytes")),
        sha256 = nullableString("sha256"),
        expectedSha256 = nullableString("expected_sha256"),
        license = getString(getColumnIndexOrThrow("license")),
        verificationState = ModelVerificationState.valueOf(getString(getColumnIndexOrThrow("verification_state"))),
        verificationNote = getString(getColumnIndexOrThrow("verification_note")),
        metadata = nullableString("metadata_json")?.let { try { json.decodeFromString<GgufMetadata>(it) } catch (_: Exception) { null } },
        installedAtMs = getLong(getColumnIndexOrThrow("installed_at_ms")),
        lastUsedAtMs = nullableLong("last_used_at_ms"),
        isActive = getInt(getColumnIndexOrThrow("is_active")) == 1,
    )

    /**
     * Safe UPSERT that performs UPDATE first and INSERT only if missing.
     * Avoids SQLite INSERT OR REPLACE (DELETE + INSERT), which would otherwise trigger
     * ON DELETE CASCADE and silently wipe child revisions, sources, messages, or decisions!
     */
    private fun upsertById(table: String, id: String, cv: ContentValues) {
        val updated = db.update(table, cv, "id = ?", arrayOf(id))
        if (updated == 0) {
            db.insertOrThrow(table, null, cv)
        }
    }

    /** Checkpoints WAL cleanly before encrypted export or diagnostics verification. */
    fun checkpointWal(): ElvynResult<Unit> = dbCall {
        db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", emptyArray()).use { it.moveToFirst() }
    }

    /** Runs SQLite/SQLCipher integrity check; returns "ok" when healthy. */
    fun integrityCheck(): ElvynResult<String> = dbCall {
        db.rawQuery("PRAGMA integrity_check", emptyArray()).use { c ->
            if (c.moveToFirst()) c.getString(0) else "unknown"
        }
    }

    /** Closes the underlying encrypted SQLCipher helper and zeroes its retained key buffer. */
    fun closeDatabase() {
        dbHelper.close()
    }

    private inline fun <T> dbCall(block: () -> T): ElvynResult<T> = ElvynResult.catching(
        mapper = { ElvynError.DatabaseError(it.message ?: "Database error", it) },
        block = block,
    )

    private inline fun <T> dbTx(block: () -> T): ElvynResult<T> = dbCall {
        db.beginTransaction()
        try {
            val result = block()
            db.setTransactionSuccessful()
            result
        } finally {
            db.endTransaction()
        }
    }

    private companion object {
        /** SQLite before 3.32 accepts 999 bound values in one statement. */
        const val MAX_QUERY_ARGUMENTS = 900
    }
}
