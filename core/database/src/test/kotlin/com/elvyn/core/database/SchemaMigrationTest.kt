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

    private fun ask(sql: String, vararg args: Any): List<String> = db.prepareStatement(sql).use { st ->
        args.forEachIndexed { i, arg -> st.setObject(i + 1, arg) }
        if (!st.execute()) return emptyList()
        st.resultSet.use { rs ->
            buildList { while (rs.next()) add((1..rs.metaData.columnCount).filter { rs.metaData.getColumnLabel(it) in setOf("id", "project_name", "project_id", "COUNT(*)") }.joinToString("/") { "${rs.getObject(it)}" }) }
        }
    }

    /** Two projects with one chat each, a chat of Atlas that is archived, and a chat outside any project. */
    private fun fillProjects() {
        createVersion2()
        migrate()
        fill(chats = 1, messagesEach = 1)
        run("INSERT INTO projects(id,name,description,instructions,created_at_ms,updated_at_ms) VALUES ('p2','Beacon','','',1,1)")
        for ((chat, project) in listOf("beacon" to "'p2'", "old" to "'p1'", "free" to "NULL")) {
            run("INSERT INTO conversations(id,project_id,title,generation_settings_json,archived,created_at_ms,updated_at_ms) VALUES ('$chat',$project,'Chat','{}',${if (chat == "old") 1 else 0},1,1)")
            // As an older version could store it: the message does not know the project of its chat.
            run("INSERT INTO messages(id,conversation_id,project_id,role,content,status,created_at_ms) VALUES ('$chat','$chat',NULL,'USER','lighthouse','COMPLETE',1)")
        }
    }

    /** AUD-014 */
    @Test
    fun aSearchOutsideProjectsNamesTheProjectOfEachResult() {
        fillProjects()
        fun find(project: String?) = ElvynQueries.found("lighthouse", "messages")!!.let { ask(it.sql + " " + ElvynQueries.searchMessages(project != null), *(it.args + listOfNotNull(project, 20)).toTypedArray()) }
            .map { row -> row.split("/").let { it.first() to it.last() } }.toSet()
        assertEquals(setOf("m1_1" to "Atlas", "old" to "Atlas", "beacon" to "Beacon", "free" to "null"), find(null))
        assertEquals("A project finds only its own chats", setOf("beacon" to "Beacon"), find("p2"))
        assertEquals(setOf("m1_1" to "Atlas", "old" to "Atlas"), find("p1"))
    }

    /** AUD-018 */
    @Test
    fun deletingAProjectKeepsOrDeletesItsChatsAsAsked() {
        fillProjects()
        assertEquals(setOf("p1/2", "p2/1"), ask(ElvynQueries.COUNT_CHATS_BY_PROJECT).toSet())

        ask(ElvynQueries.DELETE_PROJECT, "p2")
        assertEquals("Kept, and now outside any project", listOf("beacon/null", "free/null"), ask("SELECT id, project_id FROM conversations WHERE project_id IS NULL ORDER BY id"))

        ask(ElvynQueries.DELETE_CHATS_OF_PROJECT, "p1")
        ask(ElvynQueries.DELETE_PROJECT, "p1")
        assertEquals(listOf("beacon", "free"), rows("SELECT id FROM conversations ORDER BY id"))
        assertEquals(listOf("beacon", "free"), rows("SELECT id FROM messages ORDER BY id"))
        assertEquals(listOf("0"), rows("SELECT COUNT(*) FROM memories"))
        assertSearchMatchesTables()
        assertTrue(rows("PRAGMA foreign_key_check").isEmpty())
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

    /** Words of these scripts were stored as single letters, so words that only share those were found too. */
    @Test
    fun searchTellsWordsApartThatDifferInVowelSignsOnly() {
        createVersion2()
        fill(chats = 2)
        migrate()
        val texts = mapOf("day" to "दिन अच्छा था", "poor" to "दीन लोग", "rain" to "മഴ പെയ്യുന്നു, അവൻ്റെ വീട്", "zh" to "北京的天气很好", "ja" to "東京の天気はどうですか", "th" to "ราคาข้าวขึ้นทุกวัน", "en" to "Running shoes in Café Noir")
        for ((id, text) in texts) {
            run("INSERT INTO messages(id,conversation_id,project_id,role,content,status,created_at_ms) VALUES ('$id','c1','p1','USER','$text','COMPLETE',10)")
        }
        val old = rows("SELECT rowid || id || content FROM messages ORDER BY rowid")
        (ElvynSchema.V3_TO_V4_MIGRATION + ElvynSchema.V4_TO_V5_MIGRATION).forEach(::run)
        assertEquals("nothing that was written changes", old, rows("SELECT rowid || id || content FROM messages ORDER BY rowid"))
        assertSearchMatchesTables()

        fun find(words: String) = ElvynQueries.found(words, "messages")!!.let { f ->
            ask(f.sql + " " + ElvynQueries.searchMessages(false), *(f.args + 20).toTypedArray()).map { it.substringBefore("/") }
        }
        assertEquals(listOf("day"), find("दिन"))
        assertEquals(listOf("poor"), find("दीन"))
        assertEquals(listOf("rain"), find("മഴ"))
        assertEquals("the beginning of a word is enough", listOf("rain"), find("വീ"))
        assertEquals(listOf("en"), find("run cafe"))
        assertEquals("the best match comes first", "zh", find("北京天气").first())
        assertEquals("ja", find("東京").single())
        assertEquals("th", find("ข้าว").single())
        assertTrue(ElvynQueries.found("?!", "messages") == null)

        run("UPDATE messages SET content = 'रात' WHERE id = 'day'")
        assertEquals("the triggers fill the new table", listOf("day"), find("रात"))
        assertSearchMatchesTables()
        run("DELETE FROM conversations WHERE id = 'c1'")
        assertSearchMatchesTables()
    }

    @Test
    fun photosGoWithTheirMessageAndTheUpgradeKeepsTheChats() {
        createVersion2()
        fill(chats = 2)
        migrate()
        val before = rows("SELECT rowid || id || content || attachments_json FROM messages ORDER BY rowid")
        ElvynSchema.V3_TO_V4_MIGRATION.forEach(::run)
        assertEquals(before, rows("SELECT rowid || id || content || attachments_json FROM messages ORDER BY rowid"))
        assertSearchMatchesTables()

        run("INSERT INTO message_photos(id,message_id,jpeg,created_at_ms) VALUES ('ph1','m1_1',x'ffd8',1),('ph2','m2_1',x'ffd8',1)")
        run("UPDATE messages SET content = 'edited' WHERE id = 'm1_1'")
        assertEquals("changing a message keeps its photo", listOf("ph1", "ph2"), rows("SELECT id FROM message_photos ORDER BY id"))
        run("DELETE FROM conversations WHERE id = 'c1'")
        assertEquals(listOf("ph2"), rows("SELECT id FROM message_photos"))
        assertTrue(rows("PRAGMA foreign_key_check").isEmpty())
    }

    /** Version 6: search by meaning. */
    @Test
    fun aMeaningGoesWithItsTextAndStaysInItsProject() {
        fillProjects()
        val old = rows("SELECT rowid || id || content FROM messages ORDER BY rowid")
        (ElvynSchema.V3_TO_V4_MIGRATION + ElvynSchema.V4_TO_V5_MIGRATION + ElvynSchema.V5_TO_V6_MIGRATION).forEach(::run)
        assertEquals("nothing that was written changes", old, rows("SELECT rowid || id || content FROM messages ORDER BY rowid"))
        run("INSERT INTO messages(id,conversation_id,role,content,status,created_at_ms) VALUES ('live','free','ASSISTANT','still being written','STREAMING',2),('short','free','USER','yes','COMPLETE',2)")

        fun unread(kind: String) = db.prepareStatement(ElvynQueries.unreadMeanings(kind)).use { st ->
            st.setInt(1, 100)
            st.executeQuery().use { rs -> buildList { while (rs.next()) add(rs.getLong(1) to rs.getString(2)) } }
        }
        fun put(kind: String, row: Long, content: String) = db.prepareStatement(ElvynQueries.putMeaning(kind)).use { st ->
            st.setBytes(1, byteArrayOf(1)); st.setLong(2, row); st.setString(3, content); st.executeUpdate()
        }
        assertEquals("neither unfinished nor very short", listOf("word1 lighthouse"), unread("messages").map { it.second })
        assertEquals(listOf("harbour fact3", "harbour fact2", "harbour fact1"), unread("memories").map { it.second })
        for (kind in ElvynQueries.MEANING_TABLES) for ((row, content) in unread(kind)) assertEquals(1, put(kind, row, content))
        for (kind in ElvynQueries.MEANING_TABLES) assertTrue(unread(kind).isEmpty())
        val row = { id: String -> rows("SELECT rowid FROM messages WHERE id = '$id'").single().toLong() }
        assertEquals(1, put("messages", row("beacon"), "lighthouse"))
        assertEquals("a text that changed meanwhile", 0, put("messages", row("free"), "older words"))
        assertEquals("a text that is gone", 0, put("messages", 9_999, "gone"))

        val near = listOf(Near(row("beacon"), 0.7f), Near(row("old"), 0.6f), Near(row("free"), 0.65f))
        fun find(project: String?) = ElvynQueries.found(near)!!.let { ask(it.sql + " " + ElvynQueries.searchMessages(project != null), *listOfNotNull(project, 20).toTypedArray()) }
            .map { it.substringBefore("/") }
        assertEquals("the closest first", listOf("beacon", "free", "old"), find(null))
        assertEquals("the same border as the search for words", listOf("old"), find("p1"))
        assertTrue(ElvynQueries.found(emptyList<Near>()) == null)

        val read = { rows("SELECT kind || row_id FROM meanings") }
        run("UPDATE messages SET status = 'INCOMPLETE' WHERE id = 'beacon'")
        assertTrue("the words are the same", "messages${row("beacon")}" in read())
        run("UPDATE messages SET content = 'other words now' WHERE id = 'beacon'")
        run("UPDATE memories SET content = 'other' WHERE id = 'mem1'")
        assertEquals("changed texts are read again", listOf("other words now"), unread("messages").map { it.second })
        assertEquals(listOf("other"), unread("memories").map { it.second })
        run("DELETE FROM documents")
        run("DELETE FROM memories")
        run("DELETE FROM conversations")
        assertTrue("nothing is left of deleted texts", read().isEmpty())
    }

    /** Version 7: questions for the night. */
    @Test
    fun aNightQuestionGoesWithItsMessageAndForgetsDeletedDocuments() {
        fillProjects()
        val old = rows("SELECT rowid || id || content FROM messages ORDER BY rowid")
        (ElvynSchema.AFTER_V2 - ElvynSchema.V2_TO_V3_MIGRATION.toSet()).forEach(::run)
        assertEquals(old, rows("SELECT rowid || id || content FROM messages ORDER BY rowid"))
        run("INSERT INTO night_questions(message_id,model_id,read_all,notes,chunks_read,created_at_ms) VALUES ('m1_1','x',1,'granite',2,1),('beacon','x',0,'',0,2)")
        run("DELETE FROM documents WHERE id = 'd1'")
        assertEquals("words of a deleted document do not stay", listOf("0"), rows("SELECT notes || chunks_read FROM night_questions WHERE message_id = 'm1_1'"))
        run("DELETE FROM conversations WHERE id = 'beacon'")
        assertEquals(listOf("m1_1"), rows("SELECT message_id FROM night_questions"))
    }

    @Test
    fun aNewDatabaseAndAnUpgradedOneAreTheSame() {
        val schema = "SELECT type || ' ' || name || ' ' || COALESCE(sql, '') FROM sqlite_master WHERE name NOT LIKE 'sqlite_%' ORDER BY name"
        createVersion2()
        migrate()
        (ElvynSchema.V3_TO_V4_MIGRATION + ElvynSchema.V4_TO_V5_MIGRATION + ElvynSchema.V5_TO_V6_MIGRATION + ElvynSchema.V6_TO_V7_MIGRATION).forEach(::run)
        val upgraded = rows(schema)
        DriverManager.getConnection("jdbc:sqlite::memory:").use { fresh ->
            fresh.createStatement().use { st -> (ElvynSchema.V1_STATEMENTS + ElvynSchema.AFTER_V2).forEach(st::execute) }
            val created = fresh.createStatement().executeQuery(schema).use { rs -> buildList { while (rs.next()) add(rs.getString(1)) } }
            assertEquals(created, upgraded)
        }
    }
}
