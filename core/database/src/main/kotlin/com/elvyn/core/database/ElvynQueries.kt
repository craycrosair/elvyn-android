package com.elvyn.core.database

import com.elvyn.core.common.TextSafety

/** Queries that decide what crosses a project's border. Kept pure Kotlin, so host tests run the same text. */
internal object ElvynQueries {
    /** Begins a query with the table `found(id, score)`: the rows of one table that hold searched words, best first by score. */
    class Found(val sql: String, val args: List<String>)

    /**
     * [table] must have a search table named like it. Null when [query] holds no word.
     *
     * Chinese, Japanese, Thai and others put no space between words, so the search table holds whole sentences of them
     * as one word. For those the texts themselves are read. That is slower, but a phone holds few enough of them.
     */
    fun found(query: String, table: String): Found? {
        val pieces = TextSafety.unspacedPieces(query)
        if (pieces.isNotEmpty()) {
            val score = pieces.joinToString(" + ") { "(instr(lower(content), ?) > 0)" }
            return Found("WITH found(id, score) AS (SELECT * FROM (SELECT rowid, $score AS hits FROM $table) WHERE hits > 0)", pieces)
        }
        val words = TextSafety.toSafeFtsQuery(query)
        if (words.isEmpty()) return null
        return Found("WITH found(id, score) AS (SELECT rowid, -bm25(${table}_fts) FROM ${table}_fts WHERE ${table}_fts MATCH ?)", listOf(words))
    }

    /**
     * Follows [found]. Bind its words, then the project if [inOneProject], then the limit. Without a project it covers every chat, and
     * `project_name` says which project each one is from (AUD-014). The chat decides, not the message: a message can
     * still carry another project from before that was checked.
     */
    fun searchMessages(inOneProject: Boolean): String =
        """
        SELECT m.*, p.name AS project_name FROM found f
        JOIN messages m ON m.rowid = f.id
        JOIN conversations c ON c.id = m.conversation_id
        LEFT JOIN projects p ON p.id = c.project_id
        ${if (inOneProject) "WHERE c.project_id = ?" else ""}
        ORDER BY f.score DESC, m.created_at_ms DESC
        LIMIT ?
        """.trimIndent()

    /** Archived chats count too: they are kept or deleted with the rest. */
    const val COUNT_CHATS_BY_PROJECT =
        "SELECT project_id, COUNT(*) FROM conversations WHERE project_id IS NOT NULL GROUP BY project_id"

    const val DELETE_CHATS_OF_PROJECT = "DELETE FROM conversations WHERE project_id = ?"

    /** Memories, decisions and documents of the project go with it. Chats that are still there leave the project. */
    const val DELETE_PROJECT = "DELETE FROM projects WHERE id = ?"
}
