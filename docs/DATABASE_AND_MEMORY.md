# Database and Memory

Specification: [MEMORY_SPEC](MEMORY_SPEC.md). Background notes: [DATABASE_NOTES](DATABASE_NOTES.md).

## Database

- `elvyn_encrypted.db`, schema version 7 (ADR-022; version 4 adds `message_photos`, ADR-035; version 5 fills the search tables again, BUG-058; version 6 adds `meanings`, ADR-039; version 7 adds `night_questions`, ADR-042), SQLCipher 4.22.0 through direct SQL with no Room (ADR-005). WAL, foreign keys and `secure_delete` are on.
- `ElvynSchema.kt` holds the DDL, `ElvynDatabaseHelper.kt` opens and migrates, and `ElvynDatabaseRepository.kt` is the only query layer.
- Groups of tables: settings; projects and instructions; conversations and messages; memories with sources, revisions, relations and extraction queue; decisions; documents and chunks; skills; agent tasks, steps, receipts, approvals and tool calls; model registry and installations; audit events.
- FTS5 tables index messages, memories and document chunks with the `porter unicode61` tokenizer, kept in sync by triggers.

### Rules

1. Use `upsertById`, never `INSERT OR REPLACE`. Replace deletes the row first and cascades to children (BUG-016).
2. FTS rows are tied to implicit rowids. Any table rebuild must copy `rowid`, and `VACUUM` must not be run (BUG-030).
3. Every change of schema needs a version bump, a transactional migration and an instrumented test.
4. Scope queries by project in SQL, not in the prompt.

**Migration status:** V1 to V2 passed on host SQLite in an earlier session, and `SchemaMigrationTest` runs V2 to V3 on host SQLite with every unit test run. The instrumented SQLCipher test exists and builds, but has not been run since it was added.

## Memory

Pure JVM module `:core:memory`. Capture runs on the user's own messages.

```mermaid
flowchart LR
  M["User message"] --> T0["Tier 0 rules"]
  T0 -->|"clear preference or fact"| C["COMMITTED"]
  T0 -->|"conflict or sensitive"| P["PENDING_REVIEW"] -->|approve| C
  M --> Q["Tier 1 queue"] -.->|"nothing drains it yet"| X["LLM extraction"]
  C --> R["Scoped FTS retrieval"] --> CTX["ContextAssembler"]
```

- Text from documents and tools is refused as a memory source.
- Retrieval combines FTS rank, importance and pinning. There are no embeddings (LIM-004).
- Each write stores its source and a revision and returns a receipt.

### Forget requests (AUD-002, ADR-018)

1. A chat message that asks to forget something, politely or mid-sentence, never saves a memory. "Don't forget …" still does. It works while automatic capture is off.
2. `ForgetMatcher` compares it with every memory that is Global or in the same project. If nothing matches, nothing is stored and the app says nothing was deleted.
3. Otherwise a `PENDING_REVIEW` record with a `forget.` key waits on the Memory screen with its matches. Only identical wording starts ticked.
4. `confirmForget` checks the ticked ids against the matches again, then deletes them and the request in one transaction. Sources, revisions, relations, decisions and search rows cascade.

Entries that earlier versions saved by mistake go back to `PENDING_REVIEW` at start-up and on import. Nothing is deleted by that step.

Memories reach the prompt in two places, the pinned block and the newest message (ADR-020). Both are read from the database for every message, so a deleted memory leaves both. The prompt cache reuses only a beginning that is still identical, so what the model read of a deleted memory no longer counts; the text can stay in RAM until the next message or until the model is unloaded.

**What still holds the text:** chats, agent receipts, and exported backups. In the same chat the model can still read it. Importing an older backup restores the memory. The revision history of a memory that was edited to say something else is not searched.

## Projects and chats

A chat belongs to one project or to none (Global). Search inside a project finds only its chats. Search outside a project covers every chat and names the project of each result; the `search_conversations` tool follows the same rule. The project of the chat counts, not the one stored with a message.

Removing a project deletes its memories, decisions and documents. If it has chats, archived ones included, the app asks each time whether to delete them too or to move them to Global (ADR-026).
