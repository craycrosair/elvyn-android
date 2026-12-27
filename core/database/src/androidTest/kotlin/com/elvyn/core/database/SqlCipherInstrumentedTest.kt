package com.elvyn.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elvyn.core.common.ChatMessage
import com.elvyn.core.common.Conversation
import com.elvyn.core.common.MemoryLayer
import com.elvyn.core.common.MemoryRecord
import com.elvyn.core.common.MemoryScope
import com.elvyn.core.common.MemorySource
import com.elvyn.core.common.MemoryStatus
import com.elvyn.core.common.MessageRole
import com.elvyn.core.common.Project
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

            // Open with v2 helper -> triggers real SQLCipher V1 -> V2 onUpgrade transaction.
            val migratedHelper = ElvynDatabaseHelper(ctx, key.copyOf(), v1DbName)
            helper = migratedHelper
            val repo = ElvynDatabaseRepository(migratedHelper)
            assertEquals("ok", repo.integrityCheck().getOrNull())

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
            assertTrue(repo.searchMessages("gamma", "p1").any { it.id == "m4" })
            assertTrue(repo.searchMessages("alpha", "p1").any { it.id == "m2" })
            assertEquals(0, migratedHelper.writableDatabase.rawQuery("PRAGMA foreign_key_check", emptyArray()).use { it.count })

            // Verify failed/interrupted migration rolls back cleanly without corrupting version.
            val rollbackFailed = try {
                migratedHelper.onUpgrade(migratedHelper.writableDatabase, 1, 99)
                false
            } catch (_: IllegalStateException) {
                true
            }
            assertTrue("Unsupported upgrade version must throw and roll back cleanly", rollbackFailed)
            assertEquals("ok", repo.integrityCheck().getOrNull())
        } finally {
            helper?.close()
            helper = null
            ElvynDatabaseHelper.deleteDatabaseAndSidecars(ctx, v1DbName)
        }
    }
}
