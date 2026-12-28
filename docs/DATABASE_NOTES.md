# Coco Pocket AI Database Design Notes

The 58-page blueprint calls for one encrypted local database with eight-layer model-independent memory, conversation/project/document/agent persistence, FTS5 retrieval and optional vector search. This document is a schema planning checklist, not a substitute for verified migration files.

## Required logical entities

- `conversations` and `messages` (including turn ordering, model metadata, timestamps and branch/parent relationships if branching is implemented).
- `projects` and `project_instructions`.
- `memories` with layer, scope, project ID, importance, confidence, status, content, entity key, validity range, created/updated timestamps and supersession link.
- `memory_sources` linking memories to source messages/documents and exact provenance.
- `memory_revisions` or immutable revision history.
- `memory_relations` for related/superseding/contradictory records.
- `memory_extraction_queue` for async extraction and retry state.
- `documents`, `document_chunks` and source location/page/section metadata.
- `skills` and `skill_versions`.
- `agent_tasks`, `agent_steps`, `tool_calls`, `approval_requests` and action receipts.
- `model_registry` and `model_installations` (metadata and paths; model bytes stored in app-private filesystem, not SQLite).
- `audit_events` for security-relevant changes.

## Mandatory database invariants

- Foreign keys enabled and tested.
- Project-owned rows carry an explicit `project_id`; global records use a clearly defined scope value.
- Every project query filters at SQL/repository level. A project P query may include P and explicitly permitted global identity, never unrelated projects.
- Deleting a conversation does not delete durable memories derived from it unless the owner explicitly selects that associated-memory deletion behavior.
- Memory writes include source provenance and revision history.
- Conflicts are represented, not silently overwritten.
- Tool writes are idempotent and auditable where possible.
- Migrations are versioned, tested from representative old schemas and have a recovery plan.

## Search strategy

1. FTS5 is the mandatory baseline and must function without an embedding model.
2. Vector search is optional and lazy; prove the native extension ABI and SQLCipher integration on ARM64.
3. If vector search exists, combine candidate rankings with a documented RRF implementation and evaluate recall@k on a labelled set.
4. Every retrieved hit carries project/scope filtering and provenance into context assembly.

## Security and storage checklist

- SQLCipher integration and key lifecycle reviewed against current official docs.
- Database key wrapped by Android Keystore; never stored plaintext beside DB.
- Logs exclude message bodies, secrets and SQLCipher keys.
- WAL/checkpoint behavior understood for backup/export and deletion.
- Android backup disabled for unencrypted private data; explicit encrypted export/import tested.
- `secure_delete` and `VACUUM` are best-effort logical cleanup, not proof of physical NAND erasure.
- Test key loss, database corruption, process death during transaction and migration rollback/recovery.
