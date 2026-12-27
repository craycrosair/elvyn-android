package com.elvyn.core.database

/** Queries that decide what crosses a project's border. Kept pure Kotlin, so host tests run the same text. */
internal object ElvynQueries {
    /**
     * Bind the words, then the project if [inOneProject], then the limit. Without a project it covers every chat, and
     * `project_name` says which project each one is from (AUD-014). The chat decides, not the message: a message can
     * still carry another project from before that was checked.
     */
    fun searchMessages(inOneProject: Boolean): String =
        """
        SELECT m.*, p.name AS project_name FROM messages_fts f
        JOIN messages m ON m.rowid = f.rowid
        JOIN conversations c ON c.id = m.conversation_id
        LEFT JOIN projects p ON p.id = c.project_id
        WHERE messages_fts MATCH ?${if (inOneProject) " AND c.project_id = ?" else ""}
        ORDER BY bm25(messages_fts)
        LIMIT ?
        """.trimIndent()

    /** Archived chats count too: they are kept or deleted with the rest. */
    const val COUNT_CHATS_BY_PROJECT =
        "SELECT project_id, COUNT(*) FROM conversations WHERE project_id IS NOT NULL GROUP BY project_id"

    const val DELETE_CHATS_OF_PROJECT = "DELETE FROM conversations WHERE project_id = ?"

    /** Memories, decisions and documents of the project go with it. Chats that are still there leave the project. */
    const val DELETE_PROJECT = "DELETE FROM projects WHERE id = ?"
}
