# Coco Pocket AI Architecture Notes

## As implemented (2026-12-27)

```mermaid
flowchart TD
  UI["Compose screens + MainViewModel (:app)"] --> C["ElvynContainer (manual DI, one per process)"]
  C --> GEN["GenerationSessionController"]
  GEN --> INF[":core:inference InferenceCoordinator"]
  INF --> JNI["LlamaNativeBridge (JNI)"] --> CPP["elvyn_llama.cpp + elvyn_prompt.cpp + elvyn_prompt_cache.cpp"] --> LL["llama.cpp v1.2.0"]
  C --> MEM[":core:memory MemoryEngine"]
  C --> AG[":core:agent ToolPolicyExecutor, AgentTaskRunner, ContextAssembler"]
  C --> DOC[":core:documents LocalDocumentParser"]
  C --> MOD[":core:models ModelStorageManager"]
  MOD --> GATE[":core:security OfflineNetworkGate"] --> NET(("HTTPS"))
  C --> REPO[":core:database ElvynDatabaseRepository"] --> DB[("SQLCipher")]
  C --> KEY[":core:security KeystoreKeyManager"]
  KEY -. "database key" .-> DB
  MEM & AG -- "store interfaces" --> REPO
```

- **Dependency rule:** every module may depend on `:core:common`. `:core:memory` and `:core:agent` are pure JVM and reach the database only through interfaces that `ElvynContainer` implements. Only `:app` sees all modules.
- **No DI framework, no Room, no Navigation library in use.** Routes are an enum in `MainActivity`.
- **One message:** `MainViewModel.sendMessage` stores the user message, loads the model of the chat's work mode if it has one and another model is resident, `ContextAssembler` builds the prompt from instructions, memories, document chunks and history, `GenerationSessionController` inserts a `STREAMING` row, the coordinator streams tokens, the text is checkpointed to the database about every 1.5 s, and the row is finalised. Memory capture then runs on the user's text.
- **Agent scope:** seven tools exist (`search_memory`, `search_conversations`, `search_documents`, `get_project_context`, `save_memory_note`, `record_decision`, `delete_memory`). They run from UI actions only. The model does not propose tool calls yet.

Details: [NATIVE_INFERENCE](NATIVE_INFERENCE.md), [MODEL_LIFECYCLE](MODEL_LIFECYCLE.md), [DATABASE_AND_MEMORY](DATABASE_AND_MEMORY.md), [SECURITY_AND_PRIVACY](SECURITY_AND_PRIVACY.md), [STORAGE_ARCHITECTURE](STORAGE_ARCHITECTURE.md), [ANDROID_LIFECYCLE](ANDROID_LIFECYCLE.md), [BUILD_AND_RELEASE](BUILD_AND_RELEASE.md).

The sections below are the design intent. Where they differ from this section, this section describes the code.

This is the stable conceptual architecture. `MAP.md` records actual module and file paths discovered in the checkout. Update both when a boundary changes.

## System boundaries

1. **Presentation:** Compose screens, navigation, UI state and user interaction. No direct JNI, raw SQL or policy bypass.
2. **Application orchestration:** Conversation, project and agent use cases; context assembly and state transitions.
3. **Domain services:** Model management, memory, document indexing, skills, tools and permission decisions.
4. **Persistence:** Encrypted SQLite repositories, migrations, provenance, indexes and task checkpoints.
5. **Native inference:** Kotlin interface -> JNI -> C++ wrapper -> pinned llama.cpp runtime. Native handles remain private to the native module.
6. **Platform adapters:** Android Storage Access Framework, Keystore, lifecycle and memory signals. WorkManager and biometric unlock are not implemented.

## Critical design rules

- LLM model state is volatile and replaceable. Durable identity, memory, projects, documents and conversations are application data.
- The conversation orchestrator builds context from independently queried sources. The model never directly queries the database.
- Project scope is enforced in repository queries for memory, documents, conversations and tool operations.
- Inference is serialized through one coordinator by default. Do not load two large models concurrently on the target phone unless measured memory headroom proves it safe.
- UI observes typed state transitions. A UI animation is not evidence that inference, memory persistence or a tool action occurred.
- Memory extraction is queued and resource-aware; never reserve a second large model in RAM.
- Agent planning is separate from tool authorization. The model may propose; Kotlin policy decides whether a tool can execute.
- A completed write must return an actual persistence/action receipt before the assistant says it is complete.

## Context assembly order

Build a deterministic prompt within the selected model's actual token budget. What stays the same between messages comes first, because the model skips a beginning it has already read (ADR-020):
1. Identity and personality instructions, then the work mode's instructions.
2. Active project instructions.
3. Pinned memories, fenced.
4. Rolling conversation summary.
5. Recent verbatim messages, reserving output tokens. The start moves four messages at a time.
6. The newest message: skill instructions, retrieved memories and document chunks with provenance (both fenced), then the user's words.

The exact token allocations must be tuned per model/template and verified against real tokenization. Do not assume the same tokenizer or chat template across models.

## Inference coordinator

- Own model load/unload, generation, cancellation, context/KV cache, native pointer lifetime and thermal/memory backoff.
- Stream typed token/status events to Kotlin Flow.
- Marshal native calls on a dedicated dispatcher/thread; avoid blocking Compose/main thread.
- Translate native failures into stable error types (OOM, unsupported architecture, corrupt model, cancellation, native failure).
- Record Android memory-trim callbacks. The model is deliberately kept resident (ADR-010).
- Check stop/cancel atomically during generation and ensure native context is released exactly once.
- Persist conversation state independently of native KV cache.

## Offline network boundary

Keep model acquisition separate from app inference and personal-data services. No inference, memory extraction/retrieval, document parsing, tool execution or diagnostics code may make network requests. A user-initiated model download is an explicit, auditable exception. Test the boundary with network inspection; a UI toggle by itself is not a security control.

## Error handling

Every subsystem should expose typed errors, actionable recovery text and logs that omit private content. A corrupt model must not create a crash loop; a failed memory write must not be reported as saved; a failed tool call must not be reported as completed. Persist resumable agent state and idempotency information before/after side effects as appropriate.
