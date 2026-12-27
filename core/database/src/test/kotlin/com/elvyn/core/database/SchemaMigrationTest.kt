package com.elvyn.core.database

import com.elvyn.core.common.TextSafety
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

/** Runs the real schema and the version 3 migration on plain SQLite. Encryption is tested on a device. */
class SchemaMigrationTest {
    private val db: Connection = DriverManager.getConnection("jdbc:sqlite::memory:")

    @After
    fun close() = db.close()

    private fun run(sql: String) = db.createStatement().use { it.execute(sql) }

    private fun rows(sql: String): List<String> = db.createStatement().use { st ->
        st.executeQuery(sql).use { rs -> buildList { while (rs.next()) add(rs.getString(1) ?: "NULL") } }
    }

    private fun createVersion2() {
        run("PRAGMA foreign_keys = ON")
        ElvynSchema.V1_STATEMENTS.forEach(::run)
    }

    private fun migrate() = ElvynSchema.V2_TO_V3_MIGRATION.forEach(::run)

    private fun fill(chats: Int = 1, messagesEach: Int = 3) {
        run("INSERT INTO projects(id,name,description,instructions,created_at_ms,updated_at_ms) VALUES ('p1','Atlas','','',1,1)")
        for (c in 1..chats) {
            run("INSERT INTO conversations(id,project_id,title,generation_settings_json,created_at_ms,updated_at_ms) VALUES ('c$c','p1','Chat','{}',1,1)")
            for (m in 1..messagesEach) {
                run("INSERT INTO messages(id,conversation_id,project_id,role,content,status,created_at_ms) VALUES ('m${c}_$m','c$c','p1','USER','word$m lighthouse','COMPLETE',$m)")
            }
        }
        for (i in 1..3) {
            run(
                "INSERT INTO memories(id,layer,scope,project_id,entity_key,content,status,importance,confidence,pinned,revision,observed_at_ms,valid_from_ms,updated_at_ms) " +
                    "VALUES ('mem$i','PROJECT','PROJECT','p1','key.k$i','harbour fact$i','COMMITTED',0.5,0.5,0,1,1,1,1)",
            )
        }
        run("INSERT INTO documents(id,project_id,display_name,mime_type,extension,size_bytes,sha256,parser_name,parse_status,parse_message,page_count,chunk_count,imported_at_ms) VALUES ('d1','p1','n.txt','text/plain','txt',1,'x','p','OK','',1,2,1)")
        for (i in 1..2) run("INSERT INTO document_chunks(id,document_id,project_id,chunk_index,char_offset,content) VALUES ('ch$i','d1','p1',$i,0,'granite chunk$i')")
    }

    private fun assertSearchMatchesTables() {
        assertEquals(rows("SELECT rowid || content FROM messages ORDER BY rowid"), rows("SELECT rowid || content FROM messages_fts ORDER BY rowid"))
        assertEquals(rows("SELECT rowid || content FROM memories ORDER BY rowid"), rows("SELECT rowid || content FROM memories_fts ORDER BY rowid"))
        assertEquals(rows("SELECT rowid || content FROM document_chunks ORDER BY rowid"), rows("SELECT rowid || content FROM document_chunks_fts ORDER BY rowid"))
    }

    @Test
    fun anUpgradeKeepsEveryRowAndSearchFollowsLaterChanges() {
        createVersion2()
        fill()
        run("DELETE FROM messages WHERE id = 'm1_1'") // leaves a rowid gap, as real chats have
        val before = rows("SELECT rowid || id || content FROM messages ORDER BY rowid")
        migrate()
        assertEquals(before, rows("SELECT rowid || id || content FROM messages ORDER BY rowid"))
        assertSearchMatchesTables()

        run("UPDATE messages SET content = 'changed lantern' WHERE id = 'm1_2'")
        run("UPDATE memories SET content = 'changed harbour' WHERE id = 'mem2'")
        run("DELETE FROM memories WHERE id = 'mem1'")
        run("DELETE FROM document_chunks WHERE id = 'ch1'")
        run("DELETE FROM messages WHERE id = 'm1_3'")
        run("INSERT INTO messages(id,conversation_id,project_id,role,content,status,created_at_ms) VALUES ('m9','c1','p1','USER','fresh lantern','COMPLETE',9)")
        assertSearchMatchesTables()
        assertEquals(listOf("m1_2", "m9"), rows("SELECT message_id FROM messages_fts WHERE messages_fts MATCH 'lantern' ORDER BY rowid"))

        run("DELETE FROM conversations WHERE id = 'c1'")
        assertEquals(listOf("0"), rows("SELECT COUNT(*) FROM messages_fts"))
        assertTrue(rows("PRAGMA foreign_key_check").isEmpty())
    }

    @Test
    fun noTriggerIsLeftThatReadsTheWholeSearchTable() {
        createVersion2()
        migrate()
        val triggers = rows("SELECT sql FROM sqlite_master WHERE type = 'trigger' ORDER BY name")
        assertEquals(8, triggers.size)
        assertTrue(triggers.joinToString("\n"), triggers.none { Regex("DELETE FROM \\w+_fts WHERE (?!rowid = old\\.rowid)").containsMatchIn(it) })
    }

    @Test
    fun openApprovalsWithoutAProjectExpire() {
        createVersion2()
        for (status in listOf("PENDING", "APPROVED", "REJECTED")) {
            run(
                "INSERT INTO approval_requests(id,tool_name,risk_tier,summary,arguments_json,idempotency_key,status,created_at_ms) " +
                    "VALUES ('$status','delete_memory','DESTRUCTIVE_LOCAL_WRITE','','{}','$status','$status',1)",
            )
        }
        migrate()
        assertEquals(listOf("APPROVED", "EXPIRED", "REJECTED"), rows("SELECT status FROM approval_requests ORDER BY id"))
        assertEquals(listOf("NULL", "NULL", "NULL"), rows("SELECT project_id FROM approval_requests"))
    }

    /** These statements run on every delete or while a reply is written, so none of them may read a whole table. */
    @Test
    fun deletesAndLookupsUseAnIndex() {
        createVersion2()
        migrate()
        for (sql in listOf(
            "DELETE FROM messages_fts WHERE rowid = 5",
            "SELECT * FROM messages WHERE parent_message_id = 'x'",
            "SELECT * FROM memory_sources WHERE memory_id IN ('x','y')",
            "SELECT * FROM memory_revisions WHERE memory_id = 'x' ORDER BY revision DESC",
            "SELECT * FROM memory_relations WHERE from_memory_id = 'x'",
            "SELECT * FROM memory_relations WHERE to_memory_id = 'x'",
            "SELECT * FROM decisions WHERE memory_id = 'x'",
            "SELECT * FROM agent_steps WHERE task_id = 'x'",
        )) {
            val plan = db.createStatement().use { st ->
                st.executeQuery("EXPLAIN QUERY PLAN $sql").use { rs -> buildList { while (rs.next()) add(rs.getString("detail")) } }
            }
            assertTrue("$sql -> $plan", plan.none { it.startsWith("SCAN") && "VIRTUAL TABLE INDEX 0:=" !in it })
        }
    }

    /** Vowel signs were cut out of the query, which left single letters that search ignores. */
    @Test
    fun searchFindsWordsInIndianScripts() {
        createVersion2()
        migrate()
        fill()
        val texts = mapOf("ml" to "എനിക്ക് നീല നിറം ഇഷ്ടമാണ്", "hi" to "मेरी बहन दिल्ली में रहती है", "ta" to "எனக்கு காபி பிடிக்கும்")
        for ((id, text) in texts) {
            run("INSERT INTO messages(id,conversation_id,project_id,role,content,status,created_at_ms) VALUES ('$id','c1','p1','USER','$text','COMPLETE',10)")
        }
        fun find(word: String) = rows("SELECT message_id FROM messages_fts WHERE messages_fts MATCH '${TextSafety.toSafeFtsQuery(word)}'")
        assertEquals(listOf("ml"), find("നിറം"))
        assertEquals(listOf("hi"), find("दिल्ली"))
        assertEquals(listOf("ta"), find("காபி"))
    }
}
