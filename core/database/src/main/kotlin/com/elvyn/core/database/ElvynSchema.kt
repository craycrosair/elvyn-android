package com.elvyn.core.database

/**
 * Canonical versioned SQLCipher + FTS5 schema DDL.
 * [V1_STATEMENTS] holds the tables, already with the version 2 columns. Later versions are added as migrations only.
 * Kept pure Kotlin so schema integrity and invariants can also be unit-tested on host JVM.
 */
object ElvynSchema {
    /** From when the app was called ELVYN. Another name would open an empty database beside the old one. */
    const val DATABASE_NAME = "elvyn_encrypted.db"
    const val SCHEMA_VERSION = 7

    val V1_STATEMENTS: List<String> = listOf(
        // 1. App settings (Strict Offline Mode persisted default = true)
        """
        CREATE TABLE IF NOT EXISTS app_settings (
            key TEXT PRIMARY KEY NOT NULL,
            value TEXT NOT NULL,
            updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),

        // 2. Projects & explicit instructions
        """
        CREATE TABLE IF NOT EXISTS projects (
            id TEXT PRIMARY KEY NOT NULL,
            name TEXT NOT NULL,
            description TEXT NOT NULL DEFAULT '',
            instructions TEXT NOT NULL DEFAULT '',
            archived INTEGER NOT NULL DEFAULT 0,
            created_at_ms INTEGER NOT NULL,
            updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS project_instructions (
            id TEXT PRIMARY KEY NOT NULL,
            project_id TEXT NOT NULL,
            instruction_text TEXT NOT NULL,
            revision INTEGER NOT NULL DEFAULT 1,
            created_at_ms INTEGER NOT NULL,
            FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        // 3. Conversations & branching messages
        """
        CREATE TABLE IF NOT EXISTS conversations (
            id TEXT PRIMARY KEY NOT NULL,
            project_id TEXT,
            title TEXT NOT NULL,
            model_id TEXT,
            generation_settings_json TEXT NOT NULL,
            active_leaf_message_id TEXT,
            rolling_summary TEXT,
            archived INTEGER NOT NULL DEFAULT 0,
            created_at_ms INTEGER NOT NULL,
            updated_at_ms INTEGER NOT NULL,
            FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE SET NULL
        )
        """.trimIndent(),

        "CREATE INDEX IF NOT EXISTS idx_conversations_project ON conversations(project_id, updated_at_ms DESC)",

        """
        CREATE TABLE IF NOT EXISTS messages (
            id TEXT PRIMARY KEY NOT NULL,
            conversation_id TEXT NOT NULL,
            project_id TEXT,
            parent_message_id TEXT,
            role TEXT NOT NULL CHECK(role IN ('SYSTEM','USER','ASSISTANT','TOOL')),
            content TEXT NOT NULL,
            thinking_content TEXT,
            model_id TEXT,
            status TEXT NOT NULL CHECK(status IN ('COMPLETE','INCOMPLETE','STREAMING','CANCELLED','ERROR')),
            token_stats_json TEXT,
            generation_diagnostics_json TEXT,
            attachments_json TEXT NOT NULL DEFAULT '[]',
            citations_json TEXT NOT NULL DEFAULT '[]',
            memory_receipts_json TEXT NOT NULL DEFAULT '[]',
            created_at_ms INTEGER NOT NULL,
            FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE,
            FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE SET NULL,
            FOREIGN KEY (parent_message_id) REFERENCES messages(id) ON DELETE SET NULL
        )
        """.trimIndent(),

        "CREATE INDEX IF NOT EXISTS idx_messages_conversation ON messages(conversation_id, created_at_ms ASC)",
        "CREATE INDEX IF NOT EXISTS idx_messages_project ON messages(project_id, created_at_ms DESC)",

        """
        CREATE VIRTUAL TABLE IF NOT EXISTS messages_fts USING fts5(
            content,
            message_id UNINDEXED,
            conversation_id UNINDEXED,
            project_id UNINDEXED,
            tokenize='porter unicode61'
        )
        """.trimIndent(),

        """
        CREATE TRIGGER IF NOT EXISTS trg_messages_ai AFTER INSERT ON messages BEGIN
            INSERT INTO messages_fts(rowid, content, message_id, conversation_id, project_id)
            VALUES (new.rowid, new.content, new.id, new.conversation_id, COALESCE(new.project_id, ''));
        END
        """.trimIndent(),

        """
        CREATE TRIGGER IF NOT EXISTS trg_messages_ad AFTER DELETE ON messages BEGIN
            DELETE FROM messages_fts WHERE message_id = old.id;
        END
        """.trimIndent(),

        """
        CREATE TRIGGER IF NOT EXISTS trg_messages_au AFTER UPDATE OF content ON messages BEGIN
            DELETE FROM messages_fts WHERE message_id = old.id;
            INSERT INTO messages_fts(rowid, content, message_id, conversation_id, project_id)
            VALUES (new.rowid, new.content, new.id, new.conversation_id, COALESCE(new.project_id, ''));
        END
        """.trimIndent(),

        // 4. Eight-layer model-independent persistent memory
        // Layers 1..7 in 'layer'; Layer 8 temporal metadata in observed_at_ms/valid_from_ms/valid_until_ms/superseded_*
        // Hard isolation invariant: PROJECT scope MUST have non-null project_id.
        """
        CREATE TABLE IF NOT EXISTS memories (
            id TEXT PRIMARY KEY NOT NULL,
            layer TEXT NOT NULL CHECK(layer IN ('IDENTITY','SEMANTIC','EPISODIC','PROJECT','PROCEDURAL','DECISION','WORKING')),
            scope TEXT NOT NULL CHECK(scope IN ('GLOBAL','PROJECT')),
            project_id TEXT,
            entity_key TEXT NOT NULL,
            content TEXT NOT NULL,
            status TEXT NOT NULL CHECK(status IN ('CANDIDATE','PENDING_REVIEW','COMMITTED','SUPERSEDED','EXPIRED','REJECTED','DELETED')),
            importance REAL NOT NULL DEFAULT 0.5 CHECK(importance >= 0.0 AND importance <= 1.0),
            confidence REAL NOT NULL DEFAULT 0.7 CHECK(confidence >= 0.0 AND confidence <= 1.0),
            pinned INTEGER NOT NULL DEFAULT 0,
            revision INTEGER NOT NULL DEFAULT 1,
            observed_at_ms INTEGER NOT NULL,
            valid_from_ms INTEGER NOT NULL,
            valid_until_ms INTEGER,
            superseded_at_ms INTEGER,
            superseded_by_id TEXT,
            updated_at_ms INTEGER NOT NULL,
            CHECK ((scope = 'PROJECT' AND project_id IS NOT NULL) OR (scope = 'GLOBAL' AND project_id IS NULL)),
            FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        "CREATE INDEX IF NOT EXISTS idx_memories_scope_project ON memories(scope, project_id, status, layer)",
        "CREATE INDEX IF NOT EXISTS idx_memories_entity_key ON memories(entity_key, scope, project_id)",

        """
        CREATE VIRTUAL TABLE IF NOT EXISTS memories_fts USING fts5(
            content,
            entity_key,
            memory_id UNINDEXED,
            scope UNINDEXED,
            project_id UNINDEXED,
            tokenize='porter unicode61'
        )
        """.trimIndent(),

        """
        CREATE TRIGGER IF NOT EXISTS trg_memories_ai AFTER INSERT ON memories BEGIN
            INSERT INTO memories_fts(rowid, content, entity_key, memory_id, scope, project_id)
            VALUES (new.rowid, new.content, new.entity_key, new.id, new.scope, COALESCE(new.project_id, ''));
        END
        """.trimIndent(),

        """
        CREATE TRIGGER IF NOT EXISTS trg_memories_ad AFTER DELETE ON memories BEGIN
            DELETE FROM memories_fts WHERE memory_id = old.id;
        END
        """.trimIndent(),

        """
        CREATE TRIGGER IF NOT EXISTS trg_memories_au AFTER UPDATE OF content, entity_key ON memories BEGIN
            DELETE FROM memories_fts WHERE memory_id = old.id;
            INSERT INTO memories_fts(rowid, content, entity_key, memory_id, scope, project_id)
            VALUES (new.rowid, new.content, new.entity_key, new.id, new.scope, COALESCE(new.project_id, ''));
        END
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS memory_sources (
            id TEXT PRIMARY KEY NOT NULL,
            memory_id TEXT NOT NULL,
            source_type TEXT NOT NULL,
            source_id TEXT NOT NULL,
            excerpt TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL,
            FOREIGN KEY (memory_id) REFERENCES memories(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS memory_revisions (
            id TEXT PRIMARY KEY NOT NULL,
            memory_id TEXT NOT NULL,
            revision INTEGER NOT NULL,
            content TEXT NOT NULL,
            status TEXT NOT NULL,
            reason TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL,
            FOREIGN KEY (memory_id) REFERENCES memories(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS memory_relations (
            id TEXT PRIMARY KEY NOT NULL,
            from_memory_id TEXT NOT NULL,
            to_memory_id TEXT NOT NULL,
            relation_type TEXT NOT NULL CHECK(relation_type IN ('SUPERSEDES','CONTRADICTS','SUPPORTS','RELATED_TO','DERIVED_FROM')),
            note TEXT NOT NULL DEFAULT '',
            created_at_ms INTEGER NOT NULL,
            FOREIGN KEY (from_memory_id) REFERENCES memories(id) ON DELETE CASCADE,
            FOREIGN KEY (to_memory_id) REFERENCES memories(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS memory_extraction_queue (
            id TEXT PRIMARY KEY NOT NULL,
            conversation_id TEXT NOT NULL,
            message_id TEXT NOT NULL UNIQUE,
            project_id TEXT,
            status TEXT NOT NULL CHECK(status IN ('QUEUED','PROCESSING','DONE','SKIPPED','FAILED')),
            attempts INTEGER NOT NULL DEFAULT 0,
            last_error TEXT,
            created_at_ms INTEGER NOT NULL,
            updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),

        // 5. Decisions (structured rationale/alternatives/rejected/superseding)
        """
        CREATE TABLE IF NOT EXISTS decisions (
            id TEXT PRIMARY KEY NOT NULL,
            memory_id TEXT NOT NULL,
            project_id TEXT,
            title TEXT NOT NULL,
            choice TEXT NOT NULL,
            rationale TEXT NOT NULL,
            alternatives_json TEXT NOT NULL DEFAULT '[]',
            rejected_json TEXT NOT NULL DEFAULT '[]',
            open_questions_json TEXT NOT NULL DEFAULT '[]',
            status TEXT NOT NULL DEFAULT 'ACTIVE',
            superseded_by_id TEXT,
            decided_at_ms INTEGER NOT NULL,
            FOREIGN KEY (memory_id) REFERENCES memories(id) ON DELETE CASCADE,
            FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        // 6. Documents & chunks with provenance + FTS5
        """
        CREATE TABLE IF NOT EXISTS documents (
            id TEXT PRIMARY KEY NOT NULL,
            project_id TEXT,
            display_name TEXT NOT NULL,
            mime_type TEXT NOT NULL,
            extension TEXT NOT NULL,
            size_bytes INTEGER NOT NULL,
            sha256 TEXT NOT NULL,
            parser_name TEXT NOT NULL,
            parse_status TEXT NOT NULL,
            parse_message TEXT NOT NULL,
            page_count INTEGER NOT NULL DEFAULT 0,
            chunk_count INTEGER NOT NULL DEFAULT 0,
            imported_at_ms INTEGER NOT NULL,
            FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        "CREATE INDEX IF NOT EXISTS idx_documents_project ON documents(project_id, imported_at_ms DESC)",

        """
        CREATE TABLE IF NOT EXISTS document_chunks (
            id TEXT PRIMARY KEY NOT NULL,
            document_id TEXT NOT NULL,
            project_id TEXT,
            chunk_index INTEGER NOT NULL,
            page_number INTEGER,
            section_title TEXT,
            char_offset INTEGER NOT NULL,
            content TEXT NOT NULL,
            FOREIGN KEY (document_id) REFERENCES documents(id) ON DELETE CASCADE,
            FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        "CREATE INDEX IF NOT EXISTS idx_doc_chunks_doc ON document_chunks(document_id, chunk_index ASC)",

        """
        CREATE VIRTUAL TABLE IF NOT EXISTS document_chunks_fts USING fts5(
            content,
            section_title,
            chunk_id UNINDEXED,
            document_id UNINDEXED,
            project_id UNINDEXED,
            tokenize='porter unicode61'
        )
        """.trimIndent(),

        """
        CREATE TRIGGER IF NOT EXISTS trg_doc_chunks_ai AFTER INSERT ON document_chunks BEGIN
            INSERT INTO document_chunks_fts(rowid, content, section_title, chunk_id, document_id, project_id)
            VALUES (new.rowid, new.content, COALESCE(new.section_title, ''), new.id, new.document_id, COALESCE(new.project_id, ''));
        END
        """.trimIndent(),

        """
        CREATE TRIGGER IF NOT EXISTS trg_doc_chunks_ad AFTER DELETE ON document_chunks BEGIN
            DELETE FROM document_chunks_fts WHERE chunk_id = old.id;
        END
        """.trimIndent(),

        // 7. Progressive-disclosure skills
        """
        CREATE TABLE IF NOT EXISTS skills (
            id TEXT PRIMARY KEY NOT NULL,
            name TEXT NOT NULL,
            summary TEXT NOT NULL,
            trigger_keywords_json TEXT NOT NULL DEFAULT '[]',
            version INTEGER NOT NULL DEFAULT 1,
            enabled INTEGER NOT NULL DEFAULT 1,
            updated_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS skill_versions (
            id TEXT PRIMARY KEY NOT NULL,
            skill_id TEXT NOT NULL,
            version INTEGER NOT NULL,
            instructions TEXT NOT NULL,
            allowed_tools_json TEXT NOT NULL DEFAULT '[]',
            created_at_ms INTEGER NOT NULL,
            UNIQUE(skill_id, version),
            FOREIGN KEY (skill_id) REFERENCES skills(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        // 8. Resumable agent tasks, tool calls, approvals & idempotent action receipts
        """
        CREATE TABLE IF NOT EXISTS agent_tasks (
            id TEXT PRIMARY KEY NOT NULL,
            project_id TEXT,
            conversation_id TEXT,
            goal TEXT NOT NULL,
            state TEXT NOT NULL,
            current_step_index INTEGER NOT NULL DEFAULT 0,
            error_message TEXT,
            created_at_ms INTEGER NOT NULL,
            updated_at_ms INTEGER NOT NULL,
            FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE SET NULL
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS agent_steps (
            id TEXT PRIMARY KEY NOT NULL,
            task_id TEXT NOT NULL,
            step_index INTEGER NOT NULL,
            title TEXT NOT NULL,
            tool_name TEXT,
            arguments_json TEXT NOT NULL DEFAULT '{}',
            idempotency_key TEXT NOT NULL UNIQUE,
            status TEXT NOT NULL,
            output_summary TEXT,
            receipt_id TEXT,
            updated_at_ms INTEGER NOT NULL,
            FOREIGN KEY (task_id) REFERENCES agent_tasks(id) ON DELETE CASCADE
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS action_receipts (
            id TEXT PRIMARY KEY NOT NULL,
            idempotency_key TEXT NOT NULL UNIQUE,
            tool_name TEXT NOT NULL,
            risk_tier TEXT NOT NULL,
            summary TEXT NOT NULL,
            result_json TEXT NOT NULL,
            undo_payload_json TEXT,
            executed_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS approval_requests (
            id TEXT PRIMARY KEY NOT NULL,
            task_id TEXT,
            tool_name TEXT NOT NULL,
            risk_tier TEXT NOT NULL,
            summary TEXT NOT NULL,
            arguments_json TEXT NOT NULL,
            idempotency_key TEXT NOT NULL UNIQUE,
            status TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL,
            decided_at_ms INTEGER
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS tool_calls (
            id TEXT PRIMARY KEY NOT NULL,
            task_id TEXT,
            tool_name TEXT NOT NULL,
            arguments_json TEXT NOT NULL,
            origin TEXT NOT NULL,
            policy_decision TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),

        // 9. Model registry metadata (GGUF bytes NEVER stored in SQLite)
        """
        CREATE TABLE IF NOT EXISTS model_registry (
            id TEXT PRIMARY KEY NOT NULL,
            display_name TEXT NOT NULL,
            publisher TEXT NOT NULL,
            source_repo TEXT NOT NULL,
            filename TEXT NOT NULL,
            download_url TEXT NOT NULL,
            expected_size_bytes INTEGER NOT NULL,
            expected_sha256 TEXT,
            architecture TEXT NOT NULL,
            parameter_count TEXT NOT NULL,
            quantization TEXT NOT NULL,
            native_context_length INTEGER NOT NULL,
            recommended_context_length INTEGER NOT NULL,
            license TEXT NOT NULL,
            license_note TEXT NOT NULL,
            role_label TEXT NOT NULL
        )
        """.trimIndent(),

        """
        CREATE TABLE IF NOT EXISTS model_installations (
            id TEXT PRIMARY KEY NOT NULL,
            catalog_id TEXT,
            display_name TEXT NOT NULL,
            publisher TEXT NOT NULL,
            source_label TEXT NOT NULL,
            file_path TEXT NOT NULL UNIQUE,
            file_size_bytes INTEGER NOT NULL,
            sha256 TEXT,
            expected_sha256 TEXT,
            license TEXT NOT NULL,
            verification_state TEXT NOT NULL,
            verification_note TEXT NOT NULL,
            metadata_json TEXT,
            installed_at_ms INTEGER NOT NULL,
            last_used_at_ms INTEGER,
            is_active INTEGER NOT NULL DEFAULT 0
        )
        """.trimIndent(),

        // 10. Security audit log (secret-free)
        """
        CREATE TABLE IF NOT EXISTS audit_events (
            id TEXT PRIMARY KEY NOT NULL,
            category TEXT NOT NULL,
            action TEXT NOT NULL,
            severity TEXT NOT NULL,
            detail TEXT NOT NULL,
            created_at_ms INTEGER NOT NULL
        )
        """.trimIndent(),
    )

    /**
     * Rebuilds the v1 messages table because SQLite cannot widen its status CHECK in place.
     * Preserves exact rowids and rebuilds messages_fts cleanly so deleted V1 rows never cause
     * FTS5 rowid collisions (UNIQUE constraint failed) on subsequent inserts/updates.
     */
    val V1_TO_V2_MESSAGES_MIGRATION: List<String> = listOf(
        "DROP TRIGGER IF EXISTS trg_messages_ai",
        "DROP TRIGGER IF EXISTS trg_messages_ad",
        "DROP TRIGGER IF EXISTS trg_messages_au",
        "CREATE TABLE messages_v2 (id TEXT PRIMARY KEY NOT NULL, conversation_id TEXT NOT NULL, project_id TEXT, parent_message_id TEXT, role TEXT NOT NULL CHECK(role IN ('SYSTEM','USER','ASSISTANT','TOOL')), content TEXT NOT NULL, thinking_content TEXT, model_id TEXT, status TEXT NOT NULL CHECK(status IN ('COMPLETE','INCOMPLETE','STREAMING','CANCELLED','ERROR')), token_stats_json TEXT, generation_diagnostics_json TEXT, attachments_json TEXT NOT NULL DEFAULT '[]', citations_json TEXT NOT NULL DEFAULT '[]', memory_receipts_json TEXT NOT NULL DEFAULT '[]', created_at_ms INTEGER NOT NULL, FOREIGN KEY (conversation_id) REFERENCES conversations(id) ON DELETE CASCADE, FOREIGN KEY (project_id) REFERENCES projects(id) ON DELETE SET NULL, FOREIGN KEY (parent_message_id) REFERENCES messages_v2(id) ON DELETE SET NULL)",
        "INSERT INTO messages_v2(rowid, id, conversation_id, project_id, parent_message_id, role, content, thinking_content, model_id, status, token_stats_json, attachments_json, citations_json, memory_receipts_json, created_at_ms) SELECT rowid, id, conversation_id, project_id, parent_message_id, role, content, thinking_content, model_id, status, token_stats_json, attachments_json, citations_json, memory_receipts_json, created_at_ms FROM messages ORDER BY rowid ASC",
        "DROP TABLE messages",
        "ALTER TABLE messages_v2 RENAME TO messages",
        "CREATE INDEX IF NOT EXISTS idx_messages_conversation ON messages(conversation_id, created_at_ms ASC)",
        "CREATE INDEX IF NOT EXISTS idx_messages_project ON messages(project_id, created_at_ms DESC)",
        "DELETE FROM messages_fts",
        "INSERT INTO messages_fts(rowid, content, message_id, conversation_id, project_id) SELECT rowid, content, id, conversation_id, COALESCE(project_id, '') FROM messages",
        "CREATE TRIGGER IF NOT EXISTS trg_messages_ai AFTER INSERT ON messages BEGIN INSERT INTO messages_fts(rowid, content, message_id, conversation_id, project_id) VALUES (new.rowid, new.content, new.id, new.conversation_id, COALESCE(new.project_id, '')); END",
        "CREATE TRIGGER IF NOT EXISTS trg_messages_ad AFTER DELETE ON messages BEGIN DELETE FROM messages_fts WHERE message_id = old.id; END",
        "CREATE TRIGGER IF NOT EXISTS trg_messages_au AFTER UPDATE OF content ON messages BEGIN DELETE FROM messages_fts WHERE message_id = old.id; INSERT INTO messages_fts(rowid, content, message_id, conversation_id, project_id) VALUES (new.rowid, new.content, new.id, new.conversation_id, COALESCE(new.project_id, '')); END",
    )

    /**
     * Runs on new installs too, right after [V1_STATEMENTS], so both ways end with the same schema. So does every later one.
     *
     * - Search rows are removed by rowid. Finding them by an unindexed id read the whole search table, and a reply does
     *   that every 1.5 seconds while it is written. The insert triggers have always given both rows the same rowid.
     * - Child tables get the indexes that deletes and lookups need.
     * - An approval remembers its project (AUD-013). Open requests from before have none, so they expire.
     */
    val V2_TO_V3_MIGRATION: List<String> = listOf(
        "DROP TRIGGER IF EXISTS trg_messages_ad",
        "CREATE TRIGGER trg_messages_ad AFTER DELETE ON messages BEGIN DELETE FROM messages_fts WHERE rowid = old.rowid; END",
        "DROP TRIGGER IF EXISTS trg_messages_au",
        "CREATE TRIGGER trg_messages_au AFTER UPDATE OF content ON messages WHEN old.content IS NOT new.content BEGIN DELETE FROM messages_fts WHERE rowid = old.rowid; INSERT INTO messages_fts(rowid, content, message_id, conversation_id, project_id) VALUES (new.rowid, new.content, new.id, new.conversation_id, COALESCE(new.project_id, '')); END",
        "DROP TRIGGER IF EXISTS trg_memories_ad",
        "CREATE TRIGGER trg_memories_ad AFTER DELETE ON memories BEGIN DELETE FROM memories_fts WHERE rowid = old.rowid; END",
        "DROP TRIGGER IF EXISTS trg_memories_au",
        "CREATE TRIGGER trg_memories_au AFTER UPDATE OF content, entity_key ON memories WHEN old.content IS NOT new.content OR old.entity_key IS NOT new.entity_key BEGIN DELETE FROM memories_fts WHERE rowid = old.rowid; INSERT INTO memories_fts(rowid, content, entity_key, memory_id, scope, project_id) VALUES (new.rowid, new.content, new.entity_key, new.id, new.scope, COALESCE(new.project_id, '')); END",
        "DROP TRIGGER IF EXISTS trg_doc_chunks_ad",
        "CREATE TRIGGER trg_doc_chunks_ad AFTER DELETE ON document_chunks BEGIN DELETE FROM document_chunks_fts WHERE rowid = old.rowid; END",
        "CREATE INDEX IF NOT EXISTS idx_messages_parent ON messages(parent_message_id)",
        "CREATE INDEX IF NOT EXISTS idx_memories_project ON memories(project_id)",
        "CREATE INDEX IF NOT EXISTS idx_memory_sources_memory ON memory_sources(memory_id)",
        "CREATE INDEX IF NOT EXISTS idx_memory_revisions_memory ON memory_revisions(memory_id, revision DESC)",
        "CREATE INDEX IF NOT EXISTS idx_memory_relations_from ON memory_relations(from_memory_id)",
        "CREATE INDEX IF NOT EXISTS idx_memory_relations_to ON memory_relations(to_memory_id)",
        "CREATE INDEX IF NOT EXISTS idx_decisions_memory ON decisions(memory_id)",
        "CREATE INDEX IF NOT EXISTS idx_decisions_project ON decisions(project_id, decided_at_ms DESC)",
        "CREATE INDEX IF NOT EXISTS idx_doc_chunks_project ON document_chunks(project_id)",
        "CREATE INDEX IF NOT EXISTS idx_project_instructions_project ON project_instructions(project_id, revision)",
        "CREATE INDEX IF NOT EXISTS idx_agent_tasks_project ON agent_tasks(project_id)",
        "CREATE INDEX IF NOT EXISTS idx_agent_steps_task ON agent_steps(task_id, step_index)",
        "ALTER TABLE approval_requests ADD COLUMN project_id TEXT",
        "UPDATE approval_requests SET status = 'EXPIRED' WHERE status = 'PENDING'",
    )

    /**
     * Photos in chats (ADR-035). They live in the encrypted database and go with their message. A row is one JPEG of a few
     * hundred kilobytes: Android cannot read a row of two megabytes or more.
     */
    val V3_TO_V4_MIGRATION: List<String> = listOf(
        "CREATE TABLE IF NOT EXISTS message_photos (id TEXT PRIMARY KEY NOT NULL, message_id TEXT NOT NULL, jpeg BLOB NOT NULL, created_at_ms INTEGER NOT NULL, FOREIGN KEY (message_id) REFERENCES messages(id) ON DELETE CASCADE)",
        "CREATE INDEX IF NOT EXISTS idx_message_photos_message ON message_photos(message_id)",
    )

    /**
     * The search tables cut words at vowel signs, so in Hindi, Malayalam and many other scripts they stored single
     * letters and found words that only look alike. Signs now belong to their word, as in [TextSafety.words], and so do
     * the two invisible joiners at the end of the option. Only the search tables are filled again. What was written is
     * not touched, and every row keeps its number.
     */
    val V4_TO_V5_MIGRATION: List<String> = run {
        val words = "tokenize=\"porter unicode61 categories 'L* N* Co Mn Mc' tokenchars '\u200C\u200D'\""
        listOf(
            "DROP TABLE messages_fts",
            "CREATE VIRTUAL TABLE messages_fts USING fts5(content, message_id UNINDEXED, conversation_id UNINDEXED, project_id UNINDEXED, $words)",
            "INSERT INTO messages_fts(rowid, content, message_id, conversation_id, project_id) SELECT rowid, content, id, conversation_id, COALESCE(project_id, '') FROM messages",
            "DROP TABLE memories_fts",
            "CREATE VIRTUAL TABLE memories_fts USING fts5(content, entity_key, memory_id UNINDEXED, scope UNINDEXED, project_id UNINDEXED, $words)",
            "INSERT INTO memories_fts(rowid, content, entity_key, memory_id, scope, project_id) SELECT rowid, content, entity_key, id, scope, COALESCE(project_id, '') FROM memories",
            "DROP TABLE document_chunks_fts",
            "CREATE VIRTUAL TABLE document_chunks_fts USING fts5(content, section_title, chunk_id UNINDEXED, document_id UNINDEXED, project_id UNINDEXED, $words)",
            "INSERT INTO document_chunks_fts(rowid, content, section_title, chunk_id, document_id, project_id) SELECT rowid, content, COALESCE(section_title, ''), id, document_id, COALESCE(project_id, '') FROM document_chunks",
        )
    }

    /**
     * What texts mean, for search by meaning (ADR-039). One row for each message, memory and document part that was read,
     * kept outside their tables because it can be made again. A changed or deleted text takes its row with it.
     */
    val V5_TO_V6_MIGRATION: List<String> = listOf(
        "CREATE TABLE meanings (kind TEXT NOT NULL CHECK(kind IN ('messages','memories','document_chunks')), row_id INTEGER NOT NULL, vector BLOB NOT NULL, PRIMARY KEY (kind, row_id)) WITHOUT ROWID",
        "CREATE TRIGGER trg_meanings_messages_ad AFTER DELETE ON messages BEGIN DELETE FROM meanings WHERE kind = 'messages' AND row_id = old.rowid; END",
        "CREATE TRIGGER trg_meanings_messages_au AFTER UPDATE OF content ON messages WHEN old.content IS NOT new.content BEGIN DELETE FROM meanings WHERE kind = 'messages' AND row_id = old.rowid; END",
        "CREATE TRIGGER trg_meanings_memories_ad AFTER DELETE ON memories BEGIN DELETE FROM meanings WHERE kind = 'memories' AND row_id = old.rowid; END",
        "CREATE TRIGGER trg_meanings_memories_au AFTER UPDATE OF content ON memories WHEN old.content IS NOT new.content BEGIN DELETE FROM meanings WHERE kind = 'memories' AND row_id = old.rowid; END",
        "CREATE TRIGGER trg_meanings_doc_chunks_ad AFTER DELETE ON document_chunks BEGIN DELETE FROM meanings WHERE kind = 'document_chunks' AND row_id = old.rowid; END",
    )

    /**
     * Questions that wait for the night (ADR-042). A row goes with its question. The notes hold words of documents, so
     * deleting any document empties them, and the documents that are left are read again.
     */
    val V6_TO_V7_MIGRATION: List<String> = listOf(
        "CREATE TABLE night_questions (message_id TEXT PRIMARY KEY NOT NULL, model_id TEXT NOT NULL, read_all INTEGER NOT NULL, notes TEXT NOT NULL DEFAULT '', chunks_read INTEGER NOT NULL DEFAULT 0, tries INTEGER NOT NULL DEFAULT 0, created_at_ms INTEGER NOT NULL, FOREIGN KEY (message_id) REFERENCES messages(id) ON DELETE CASCADE)",
        "CREATE TRIGGER trg_night_documents_ad AFTER DELETE ON documents BEGIN UPDATE night_questions SET notes = '', chunks_read = 0; END",
    )

    /** What a new database needs after [V1_STATEMENTS], which already hold version 2. */
    val AFTER_V2: List<String> = V2_TO_V3_MIGRATION + V3_TO_V4_MIGRATION + V4_TO_V5_MIGRATION + V5_TO_V6_MIGRATION + V6_TO_V7_MIGRATION
}
