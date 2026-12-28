package com.elvyn.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elvyn.core.common.ApprovalRequest
import com.elvyn.core.common.ApprovalStatus
import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.Conversation
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemorySource
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.MessageAttachment
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.MessageStatus
import com.elvyn.core.common.NightQuestion
import com.elvyn.core.common.Project
import com.elvyn.core.common.RiskTier
import net.zetetic.database.sqlcipher.SQLiteDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Instrumented verification for real SQLCipher encryption, key enforcement,
 * safe UPSERT (zero ON DELETE CASCADE data loss), and hard SQL project isolation.
 * Requires an Android device or emulator (NOT run on host JVM).
 */
@RunWith(AndroidJUnit4::class)
class SqlCipherInstrumentedTest {
    private val testDbName = "elvyn_test_encrypted.db"
    private lateinit var ctx: Context
    private var helper: ElvynDatabaseHelper? = null

    @After
    fun tearDown() {
        helper?.close()
        if (::ctx.isInitialized) {
            ctx.deleteDatabase(testDbName)
        }
    }

    @Test
    fun encryptedDatabaseBlocksPlaintextHeaderAndWrongKey() {
        ctx = ApplicationProvider.getApplicationContext()
        ElvynDatabaseHelper.ensureLoaded()
        val key = ByteArray(32) { (it + 1).toByte() }
        helper = ElvynDatabaseHelper(ctx, key.copyOf(), testDbName)
        val repo = ElvynDatabaseRepository(helper!!)
        repo.setSetting("secret_probe", "sensitive_value_xyz")
        helper!!.close()

        val dbFile = File(ctx.getDatabasePath(testDbName).absolutePath)
        val header = dbFile.readBytes().take(16).toByteArray()
        val sqlitePlainHeader = "SQLite format 3\u0000".toByteArray(Charsets.US_ASCII)
        assertFalse("Database header must not be plaintext SQLite!", header.contentEquals(sqlitePlainHeader))

        var failedWrongKey = false
        try {
            val wrong = SQLiteDatabase.openDatabase(
                dbFile.absolutePath,
                ByteArray(32) { 0x55.toByte() },
                null,
                SQLiteDatabase.OPEN_READONLY,
                null,
                null,
            )
            wrong.rawQuery("SELECT value FROM app_settings", emptyArray()).use { it.moveToFirst() }
            wrong.close()
        } catch (_: Exception) {
            failedWrongKey = true
        }
        assertTrue("Opening encrypted DB with wrong key must fail", failedWrongKey)
    }

    @Test
    fun upsertPreservesChildMessagesRevisionsAndProjectIsolation() {
        ctx = ApplicationProvider.getApplicationContext()
        ElvynDatabaseHelper.ensureLoaded()
        helper = ElvynDatabaseHelper(ctx, ByteArray(32) { 7 }, testDbName)
        val repo = ElvynDatabaseRepository(helper!!)

        val now = 1_000_000L
        assertTrue(repo.createProject(Project("p1", "Atlas", "", "", now, now)).isOk)
        assertTrue(repo.createProject(Project("p2", "Beacon", "", "", now, now)).isOk)

        // Conversation update must NOT cascade-delete child messages!
        val conv = Conversation("c1", "p1", "Initial", null, createdAtMs = now, updatedAtMs = now)
        assertTrue(repo.upsertConversation(conv).isOk)
        assertTrue(repo.insertMessage(ChatMessage("m1", "c1", "p1", null, MessageRole.USER, "hello", createdAtMs = now)).isOk)
        assertTrue(repo.upsertConversation(conv.copy(title = "Renamed", updatedAtMs = now + 5)).isOk)
        assertEquals(1, repo.listMessages("c1").size)

        // Memory update must NOT cascade-delete prior revisions or sources!
        val mem = MemoryRecord(
            id = "mem1", layer = MemoryLayer.PROJECT, scope = MemoryScope.PROJECT, projectId = "p1",
            entityKey = "atlas.db", content = "Uses SQLCipher", status = MemoryStatus.COMMITTED,
            importance = 0.8f, confidence = 0.9f, revision = 1,
            observedAtMs = now, validFromMs = now, updatedAtMs = now,
        )
        val src = MemorySource("s1", "mem1", "USER_DIRECT", "m1", "Uses SQLCipher", now)
        assertTrue(repo.upsertMemoryWithProvenance(mem, listOf(src), "INITIAL").isOk)
        assertTrue(repo.upsertMemoryWithProvenance(mem.copy(content = "Uses SQLCipher WAL", revision = 2, updatedAtMs = now + 10), emptyList(), "USER_EDIT").isOk)
        assertEquals(2, repo.listMemoryRevisions("mem1").size)
        assertEquals(1, repo.getMemory("mem1")!!.sources.size)

        // Cross-project isolation
        val memP2 = mem.copy(id = "mem2", projectId = "p2", entityKey = "beacon.gpu", content = "Beacon Vulkan shader pipeline")
        assertTrue(repo.upsertMemoryWithProvenance(memP2, emptyList(), "INIT").isOk)
        val hitsP1 = repo.searchMemoriesScoped("Vulkan SQLCipher", projectId = "p1", includeGlobalIdentity = true, limit = 10)
        assertTrue(hitsP1.any { it.memory.id == "mem1" })
        assertTrue("Cross-project leak in SQLCipher query!", hitsP1.none { it.memory.id == "mem2" })
        assertEquals("ok", repo.integrityCheck().getOrNull())

        // Verify PRAGMA foreign_keys and PRAGMA secure_delete remain active under WAL mode
        val db = helper!!.writableDatabase
        val fk = db.rawQuery("PRAGMA foreign_keys", emptyArray()).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        val sd = db.rawQuery("PRAGMA secure_delete", emptyArray()).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
        assertEquals(1, fk)
        assertEquals(1, sd)

        // Conversation rename & archive/unarchive
        assertTrue(repo.renameConversation("c1", "Atlas architecture").isOk)
        assertEquals("Atlas architecture", repo.getConversation("c1")!!.title)
        assertTrue(repo.setConversationArchived("c1", true).isOk)
        assertTrue(repo.listConversations("p1", filterByProject = true, includeArchived = false).none { it.id == "c1" })
        assertTrue(repo.listConversations("p1", filterByProject = true, includeArchived = true).any { it.id == "c1" })
        assertTrue(repo.setConversationArchived("c1", false).isOk)

        // Interrupted STREAMING message recovery on restart
        assertTrue(
            repo.insertMessage(
                ChatMessage("m_stream", "c1", "p1", "m1", MessageRole.ASSISTANT, "partial text", status = com.elvyn.core.common.MessageStatus.STREAMING, createdAtMs = now + 20),
            ).isOk,
        )
        assertEquals(1, repo.recoverInterruptedStreamingMessages().getOrNull())
        val recovered = repo.listMessages("c1").first { it.id == "m_stream" }
        assertEquals(com.elvyn.core.common.MessageStatus.INCOMPLETE, recovered.status)
        assertEquals("partial text", recovered.content)

        // Close & delete DB + WAL/SHM/journal sidecars cleanly
        helper!!.close()
        helper = null
        val remaining = ElvynDatabaseHelper.deleteDatabaseAndSidecars(ctx, testDbName)
        assertTrue("Expected zero remaining DB files: $remaining", remaining.isEmpty())
    }

    @Test
    fun deletingSeveralMemoriesIsAllOrNothingAndClearsEveryCopy() {
        ctx = ApplicationProvider.getApplicationContext()
        ElvynDatabaseHelper.ensureLoaded()
        helper = ElvynDatabaseHelper(ctx, ByteArray(32) { 11 }, testDbName)
        val repo = ElvynDatabaseRepository(helper!!)
        for (id in listOf("a", "b", "keep")) {
            val mem = MemoryRecord(
                id = id, layer = MemoryLayer.SEMANTIC, scope = MemoryScope.GLOBAL, projectId = null,
                entityKey = "remember.$id", content = "Zanzibar $id", status = MemoryStatus.COMMITTED,
                importance = 0.8f, confidence = 0.9f, observedAtMs = 1L, validFromMs = 1L, updatedAtMs = 1L,
            )
            assertTrue(repo.upsertMemoryWithProvenance(mem, listOf(MemorySource("s_$id", id, "USER_DIRECT", "m", "Zanzibar", 1L)), "INIT").isOk)
        }

        assertTrue("A missing id must fail the whole delete", repo.deleteMemoriesHard(listOf("a", "missing")).isErr)
        assertEquals(3, repo.listMemories().size)

        assertEquals(2, repo.deleteMemoriesHard(listOf("a", "b")).getOrNull()!!.size)
        assertEquals(listOf("keep"), repo.searchMemoriesScoped("Zanzibar", projectId = null).map { it.memory.id })
        for (table in listOf("memories", "memories_fts", "memory_sources", "memory_revisions")) {
            val left = helper!!.writableDatabase.rawQuery("SELECT COUNT(*) FROM $table", emptyArray()).use { it.moveToFirst(); it.getInt(0) }
            assertEquals(table, 1, left)
        }
    }

    @Test
    fun migratesRealV1EncryptedDbWithDeletedRowsPreservingFtsAndIntegrity() {
        ctx = ApplicationProvider.getApplicationContext()
        ElvynDatabaseHelper.ensureLoaded()
        val v1DbName = "elvyn_test_v1_mig.db"
        val key = ByteArray(32) { 19 }
        try {
            val dbPath = ctx.getDatabasePath(v1DbName).apply { parentFile?.mkdirs() }
            val v1 = SQLiteDatabase.openOrCreateDatabase(dbPath, key.copyOf(), null, null, null)
            v1.rawQuery("PRAGMA foreign_keys = ON;", emptyArray()).use { it.moveToFirst() }
            v1.beginTransaction()
            try {
                // Reproduce exact V1 schema (no generation_diagnostics_json, no INCOMPLETE status).
                ElvynSchema.V1_STATEMENTS.forEach { stmt ->
                    val v1Stmt = if (stmt.contains("CREATE TABLE IF NOT EXISTS messages (")) {
                        stmt
                            .replace("'INCOMPLETE',", "")
                            .replace("generation_diagnostics_json TEXT,\n", "")
                    } else stmt
                    v1.execSQL(v1Stmt)
                }
                v1.execSQL("INSERT INTO projects(id,name,description,instructions,created_at_ms,updated_at_ms) VALUES ('p1','Atlas','','',100,100)")
                v1.execSQL("INSERT INTO conversations(id,project_id,title,generation_settings_json,created_at_ms,updated_at_ms) VALUES ('c1','p1','V1 chat','{}',100,100)")
                v1.execSQL("INSERT INTO messages(id,conversation_id,project_id,role,content,status,created_at_ms) VALUES ('m1','c1','p1','USER','deleted message','COMPLETE',101)")
                v1.execSQL("INSERT INTO messages(id,conversation_id,project_id,role,content,status,created_at_ms) VALUES ('m2','c1','p1','USER','alpha survived','COMPLETE',102)")
                // Create rowid gap (rowid 1 deleted, rowid 2 & 3 remain) to catch FTS5 rowid collisions!
                v1.execSQL("DELETE FROM messages WHERE id = 'm1'")
                v1.execSQL("INSERT INTO messages(id,conversation_id,project_id,role,content,status,created_at_ms) VALUES ('m3','c1','p1','ASSISTANT','beta survived','COMPLETE',103)")
                v1.version = 1
                v1.setTransactionSuccessful()
            } finally {
                v1.endTransaction()
                v1.close()
            }

            // Opening runs the real SQLCipher upgrade from version 1 to the current one in one transaction.
            val migratedHelper = ElvynDatabaseHelper(ctx, key.copyOf(), v1DbName)
            helper = migratedHelper
            val repo = ElvynDatabaseRepository(migratedHelper)
            assertEquals("ok", repo.integrityCheck().getOrNull())
            assertEquals(ElvynSchema.SCHEMA_VERSION, migratedHelper.writableDatabase.version)

            // Verify existing rows survived & INCOMPLETE + generation_diagnostics_json work post-migration.
            val rows = repo.listMessages("c1")
            assertEquals(listOf("m2", "m3"), rows.map { it.id })
            val newMsg = ChatMessage(
                id = "m4", conversationId = "c1", projectId = "p1", parentMessageId = "m3",
                role = MessageRole.ASSISTANT, content = "gamma incomplete",
                status = com.elvyn.core.common.MessageStatus.INCOMPLETE,
                generationDiagnostics = com.elvyn.core.common.GenerationDiagnostics(100, 10, 50, 10, 10, com.elvyn.core.common.GenerationFinishReason.MAX_OUTPUT_TOKENS),
                createdAtMs = 104,
            )
            assertTrue("Insert after V1->V2 migration must not collide in messages_fts", repo.insertMessage(newMsg).isOk)
            assertTrue(repo.searchMessages("gamma", "p1").any { it.message.id == "m4" })
            assertTrue(repo.searchMessages("alpha", "p1").any { it.message.id == "m2" })
            assertEquals(0, migratedHelper.writableDatabase.rawQuery("PRAGMA foreign_key_check", emptyArray()).use { it.count })

            // A migration that fails half way: the messages table is rebuilt first, then version 3 finds its column taken.
            assertTrue(runCatching { migratedHelper.onUpgrade(migratedHelper.writableDatabase, 1, 99) }.isFailure)
            assertEquals("Nothing of the failed migration may stay", listOf("m2", "m3", "m4"), repo.listMessages("c1").map { it.id })
            assertTrue(repo.searchMessages("alpha", "p1").any { it.message.id == "m2" })
            assertTrue(runCatching { migratedHelper.onUpgrade(migratedHelper.writableDatabase, ElvynSchema.SCHEMA_VERSION, 99) }.isFailure)
            assertEquals(ElvynSchema.SCHEMA_VERSION, migratedHelper.writableDatabase.version)
            assertEquals("ok", repo.integrityCheck().getOrNull())
        } finally {
            helper?.close()
            helper = null
            ElvynDatabaseHelper.deleteDatabaseAndSidecars(ctx, v1DbName)
        }
    }

    /** AUD-013: a phone on version 2 keeps its data, old open approvals expire and new ones remember their project. */
    @Test
    fun migratesVersion2AndApprovalsKeepTheirProject() {
        ctx = ApplicationProvider.getApplicationContext()
        ElvynDatabaseHelper.ensureLoaded()
        val key = ByteArray(32) { 23 }
        val dbPath = ctx.getDatabasePath(testDbName).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(dbPath, key.copyOf(), null, null, null).use { v2 ->
            ElvynSchema.V1_STATEMENTS.forEach { v2.execSQL(it) }
            v2.execSQL("INSERT INTO conversations(id,title,generation_settings_json,created_at_ms,updated_at_ms) VALUES ('c1','V2 chat','{}',1,1)")
            v2.execSQL("INSERT INTO messages(id,conversation_id,role,content,status,created_at_ms) VALUES ('m1','c1','USER','lighthouse one','COMPLETE',1)")
            v2.execSQL("INSERT INTO messages(id,conversation_id,role,content,status,created_at_ms) VALUES ('m2','c1','USER','lighthouse two','COMPLETE',2)")
            v2.execSQL("INSERT INTO approval_requests(id,tool_name,risk_tier,summary,arguments_json,idempotency_key,status,created_at_ms) VALUES ('old','delete_memory','DESTRUCTIVE_LOCAL_WRITE','','{}','k_old','PENDING',1)")
            v2.version = 2
        }

        helper = ElvynDatabaseHelper(ctx, key.copyOf(), testDbName)
        val repo = ElvynDatabaseRepository(helper!!)
        assertEquals(ElvynSchema.SCHEMA_VERSION, helper!!.writableDatabase.version)
        assertEquals(listOf("m1", "m2"), repo.listMessages("c1").map { it.id })
        assertTrue(repo.insertMessage(repo.listMessages("c1").first().copy(content = "harbour one"), updateActiveLeaf = false).isOk)
        assertEquals(listOf("m2"), repo.searchMessages("lighthouse", null).map { it.message.id })
        assertEquals(listOf("m1"), repo.searchMessages("harbour", null).map { it.message.id })
        assertTrue(repo.listApprovals(ApprovalStatus.PENDING).isEmpty())

        val request = ApprovalRequest(
            id = "new", taskId = null, toolName = "delete_memory", riskTier = RiskTier.DESTRUCTIVE_LOCAL_WRITE, summary = "",
            argumentsJson = "{}", idempotencyKey = "k_new", status = ApprovalStatus.PENDING, createdAtMs = 2, projectId = "atlas",
        )
        repo.upsertApproval(request)
        assertEquals(listOf(request), repo.listApprovals(ApprovalStatus.PENDING))
        assertTrue(repo.decideApproval("new", ApprovalStatus.APPROVED, 3))
        assertFalse("One answer only", repo.decideApproval("new", ApprovalStatus.REJECTED, 4))
        assertEquals("ok", repo.integrityCheck().getOrNull())
    }

    /** A phone on version 3 keeps its chats, and can then store photos that go with their message. */
    @Test
    fun migratesVersion3AndStoresPhotosWithTheirMessage() {
        ctx = ApplicationProvider.getApplicationContext()
        ElvynDatabaseHelper.ensureLoaded()
        val key = ByteArray(32) { 29 }
        val dbPath = ctx.getDatabasePath(testDbName).apply { parentFile?.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(dbPath, key.copyOf(), null, null, null).use { v3 ->
            ElvynSchema.V1_STATEMENTS.forEach { v3.execSQL(it) }
            ElvynSchema.V2_TO_V3_MIGRATION.forEach { v3.execSQL(it) }
            v3.execSQL("INSERT INTO conversations(id,title,generation_settings_json,created_at_ms,updated_at_ms) VALUES ('c1','V3 chat','{}',1,1)")
            v3.execSQL("INSERT INTO messages(id,conversation_id,role,content,status,created_at_ms) VALUES ('m1','c1','USER','lighthouse one','COMPLETE',1)")
            v3.execSQL("INSERT INTO messages(id,conversation_id,role,content,status,created_at_ms) VALUES ('m2','c1','ASSISTANT','lighthouse two','COMPLETE',2)")
            v3.execSQL("INSERT INTO messages(id,conversation_id,role,content,status,created_at_ms) VALUES ('day','c1','USER','दिन अच्छा था','COMPLETE',3),('poor','c1','USER','दीन लोग','COMPLETE',3),('zh','c1','USER','北京的天气很好','COMPLETE',3)")
            v3.version = 3
        }

        helper = ElvynDatabaseHelper(ctx, key.copyOf(), testDbName)
        val repo = ElvynDatabaseRepository(helper!!)
        assertEquals(ElvynSchema.SCHEMA_VERSION, helper!!.writableDatabase.version)
        assertEquals(setOf("m1", "m2", "day", "poor", "zh"), repo.listMessages("c1").map { it.id }.toSet())
        assertEquals(setOf("m1", "m2"), repo.searchMessages("lighthouse", null).map { it.message.id }.toSet())
        // Version 5 keeps vowel signs with their word and finds text without spaces (BUG-058).
        assertEquals(listOf("day"), repo.searchMessages("दिन", null).map { it.message.id })
        assertEquals(listOf("zh"), repo.searchMessages("天气", null).map { it.message.id })

        // Version 6 remembers what texts mean (ADR-039).
        val unread = repo.unreadMeanings(10)
        assertTrue("$unread", unread.any { it.content == "lighthouse two" })
        assertTrue(repo.putMeanings(unread.map { it to byteArrayOf(1, -2) }).isOk)
        assertTrue(repo.unreadMeanings(10).isEmpty())
        val seen = mutableListOf<Near>()
        repo.forEachMeaning("messages") { row, vector -> assertTrue(vector.contentEquals(byteArrayOf(1, -2))); seen += Near(row, 0.75f) }
        assertEquals(unread.size, seen.size)
        assertTrue(repo.nearMessages(seen, null, limit = 10).any { it.message.id == "m2" })
        assertTrue(repo.nearMessages(seen, "elsewhere", limit = 10).isEmpty())

        // Version 7: questions for the night (ADR-042).
        val night = NightQuestion("m1", "model", readAll = true)
        assertTrue(repo.putNightQuestion(night).isOk)
        assertTrue(repo.putNightQuestion(night.copy(notes = "so far", chunksRead = 5, tries = 1)).isOk)
        assertEquals(listOf(night.copy(notes = "so far", chunksRead = 5, tries = 1)), repo.listNightQuestions())
        assertEquals("c1", repo.findMessage("m1")?.conversationId)

        val photo = ByteArray(300_000) { (it * 31).toByte() }
        val question = ChatMessage(
            "m3", "c1", null, "m2", MessageRole.USER, "What is this?", createdAtMs = 9,
            attachments = listOf(MessageAttachment("p1", MessageAttachment.PHOTO, "Photo")),
        )
        assertTrue(repo.insertWithPhotos(question, mapOf("p1" to photo)).isOk)
        assertEquals(listOf("p1"), repo.listMessages("c1").last().photoIds)
        assertTrue(photo.contentEquals(repo.getPhoto("p1")))
        assertTrue("Storing the message again must not drop its photo", repo.insertMessage(question.copy(content = "What was this?")).isOk)
        assertTrue(photo.contentEquals(repo.getPhoto("p1")))

        // A picture that the app made comes into a message that is in the chat already (ADR-051).
        val making = ChatMessage("m4", "c1", null, "m3", MessageRole.ASSISTANT, "not finished", status = MessageStatus.STREAMING, createdAtMs = 10)
        assertTrue(repo.insertMessage(making).isOk)
        val made = making.copy(content = "done", status = MessageStatus.COMPLETE, attachments = listOf(MessageAttachment("p2", MessageAttachment.PHOTO, "Picture")))
        assertTrue(repo.insertWithPhotos(made, mapOf("p2" to photo), updateActiveLeaf = false).isOk)
        assertEquals(made, repo.listMessages("c1").last())
        assertTrue(photo.contentEquals(repo.getPhoto("p2")))
        assertEquals("ok", repo.integrityCheck().getOrNull())

        assertTrue(repo.deleteConversation("c1").isOk)
        assertEquals("A deleted chat leaves no photo behind", null, repo.getPhoto("p1") ?: repo.getPhoto("p2"))
        assertTrue(repo.listNightQuestions().isEmpty())
        repo.forEachMeaning("messages") { _, _ -> throw AssertionError("A deleted chat leaves its meaning behind") }
    }

    /** AUD-015: a late read used to create a new database with an all-zero key. */
    @Test
    fun aClosedDatabaseIsNeverOpenedAgain() {
        ctx = ApplicationProvider.getApplicationContext()
        ElvynDatabaseHelper.ensureLoaded()
        helper = ElvynDatabaseHelper(ctx, ByteArray(32) { 5 }, testDbName)
        val repo = ElvynDatabaseRepository(helper!!)
        repo.setSetting("probe", "x")
        repo.closeDatabase()
        assertTrue(ElvynDatabaseHelper.deleteDatabaseAndSidecars(ctx, testDbName).isEmpty())

        assertTrue(runCatching { repo.getSetting("probe", "") }.isFailure)
        assertTrue(repo.deleteConversation("c").isErr)
        assertFalse(ctx.getDatabasePath(testDbName).exists())
    }

    /** AUD-022: an expired memory was still put into prompts, and sources were read one memory at a time. */
    @Test
    fun expiredMemoriesStayOutOfSearchAndEveryMemoryKeepsItsSources() {
        ctx = ApplicationProvider.getApplicationContext()
        ElvynDatabaseHelper.ensureLoaded()
        helper = ElvynDatabaseHelper(ctx, ByteArray(32) { 9 }, testDbName)
        val repo = ElvynDatabaseRepository(helper!!)
        for (id in listOf("valid", "expired")) {
            val memory = MemoryRecord(
                id = id, layer = MemoryLayer.IDENTITY, scope = MemoryScope.GLOBAL, projectId = null, entityKey = "pref.$id",
                content = "Lantern $id", status = MemoryStatus.COMMITTED, importance = 0.5f, confidence = 0.5f, pinned = true,
                observedAtMs = 1, validFromMs = 1, updatedAtMs = 1, validUntilMs = if (id == "expired") 2L else null,
            )
            val sources = (1..2).map { MemorySource("$id$it", id, "USER_DIRECT", "m$it", "part $it", 1) }
            assertTrue(repo.upsertMemoryWithProvenance(memory, sources, "INIT").isOk)
        }
        assertEquals(listOf("valid"), repo.searchMemoriesScoped("Lantern", projectId = null).map { it.memory.id })
        assertEquals(listOf("valid"), repo.listPinnedIdentityMemories().map { it.id })
        assertEquals(
            mapOf("valid" to listOf("valid1", "valid2"), "expired" to listOf("expired1", "expired2")),
            repo.listMemories().associate { m -> m.id to m.sources.map { it.id } },
        )
    }

    /** AUD-014 and AUD-018, through the real repository. */
    @Test
    fun searchNamesTheProjectAndDeletingAProjectAsksAboutItsChats() {
        ctx = ApplicationProvider.getApplicationContext()
        ElvynDatabaseHelper.ensureLoaded()
        helper = ElvynDatabaseHelper(ctx, ByteArray(32) { 11 }, testDbName)
        val repo = ElvynDatabaseRepository(helper!!)
        for ((project, name) in listOf("p1" to "Atlas", "p2" to "Beacon")) assertTrue(repo.createProject(Project(project, name, "", "", 1, 1)).isOk)
        for ((chat, project) in listOf("c1" to "p1", "c2" to "p2", "c3" to null)) {
            assertTrue(repo.upsertConversation(Conversation(chat, project, "Chat", null, createdAtMs = 1, updatedAtMs = 1)).isOk)
            assertTrue(repo.insertMessage(ChatMessage("m$chat", chat, project, null, MessageRole.USER, "lighthouse", createdAtMs = 1)).isOk)
        }
        fun find(project: String?) = repo.searchMessages("lighthouse", project).associate { it.message.id to it.projectName }
        assertEquals(mapOf("mc1" to "Atlas", "mc2" to "Beacon", "mc3" to null), find(null))
        assertEquals(mapOf("mc1" to "Atlas"), find("p1"))
        assertEquals(mapOf("p1" to 1, "p2" to 1), repo.countChatsByProject())

        assertTrue(repo.deleteProject("p1", deleteChats = false).isOk)
        assertTrue(repo.deleteProject("p2", deleteChats = true).isOk)
        assertEquals(mapOf("mc1" to null, "mc3" to null), find(null))
        assertEquals(null, repo.getConversation("c1")!!.projectId)
        assertEquals(null, repo.getConversation("c2"))
        assertEquals("ok", repo.integrityCheck().getOrNull())
    }
}
