# Coco Pocket AI: guide for Claude Code

**`AGENTS.md` is the operating contract and wins over this file.** Read it first, then [docs/CLAUDE_HANDOFF.md](docs/CLAUDE_HANDOFF.md) for the current state and [docs/NEXT_WORK.md](docs/NEXT_WORK.md) for what to do next. Use [MAP.md](MAP.md) to find files and [docs/DECISIONS.md](docs/DECISIONS.md) before changing a design. `MASTER_PROMPT.md` is the original product brief.

## What this is

Coco Pocket AI is a native Android AI assistant that runs open-weight models on the phone. Chats, memory, projects and documents stay on the device, encrypted. The target is a Nothing Phone (2a) Plus. It is an alpha and **has not been verified on that phone**.

The app was called ELVYN until 2026-12-28 (ADR-040). Packages, file names and stored names keep `elvyn`, because changing them would lose people's data.

App id `com.elvyn.app`, version `0.1.0-alpha1`. The repository is **public** (owner decision, 2026-12-27) and has no project licence. Everything pushed is visible to anyone.

## Stack

Kotlin 2.2.10, AGP 9.3.1, Gradle 9.5.0, Compose BOM 2025.12.01, SDK 36 (min 28), NDK 28.2.13676358, CMake 3.31.6, C++20, llama.cpp v1.2.0, SQLCipher 4.22.0. Use JDK 21. Do not bump versions casually: see BUG-001 and BUG-003.

## Modules

| Module | Role |
|---|---|
| `:app` | Compose UI, `MainViewModel`, `ElvynContainer` (manual DI), generation session, factory reset |
| `:core:common` | Results, errors, domain models, offline policy, text safety |
| `:core:security` | Keystore, export encryption, the only network gate |
| `:core:database` | SQLCipher schema, migrations, repository |
| `:core:inference` | JNI, C++, `InferenceCoordinator` |
| `:core:models` | Catalog, download, import, GGUF parser, storage layout |
| `:core:memory` | Memory rules and retrieval (pure JVM) |
| `:core:documents` | File parsing and chunking |
| `:core:agent` | Tools, approvals, tasks, prompt assembly (pure JVM) |
| `:core:designsystem` | Tokens, theme, glyphs, mascot |

## Commands

```bash
export JAVA_HOME=/path/to/jdk-21
./scripts/bootstrap_native.sh          # once per clone; the build fails without it
./gradlew test                         # unit tests
./scripts/native_host_tests.sh         # prompt tokenising, on the computer
./gradlew :core:inference:testDebugUnitTest --tests '*BlockingProducerStreamTest'
./gradlew :app:assembleDebug           # add -Pelvyn.abis=x86_64 for a faster build
./gradlew :app:assembleRelease         # unsigned
./gradlew :app:lintDebug
./scripts/static_checks.sh
./gradlew :core:database:connectedDebugAndroidTest   # needs a device
```

## Rules that are easy to break

- **Inference threading.** Native generation blocks its single thread for the whole reply. Never collect the stream on that thread (AUD-001). See [NATIVE_INFERENCE](docs/NATIVE_INFERENCE.md).
- **Prompt tokens.** Tokenise prompt parts separately. Joining them lets document text become control tokens (AUD-003).
- **Database writes.** Use `upsertById`, not `INSERT OR REPLACE`, which cascades deletes. Never run `VACUUM`. Migrations must keep `rowid`, or search breaks. See [DATABASE_AND_MEMORY](docs/DATABASE_AND_MEMORY.md).
- **Database key.** Never overwrite or regenerate a stored key envelope. That makes the user's data unreadable.
- **Network.** Only `OfflineNetworkGate` may open a connection, and only model downloads use it.
- **LazyColumn keys** must be unique across the whole list; duplicates crash (BUG-018).
- **Catching errors.** `catch (Exception)` misses `StackOverflowError` and `OutOfMemoryError`. Bound untrusted input instead.
- **Lifecycle.** No heavy work in `onCreate`. The model stays loaded in the background on purpose (ADR-010).
- **Forget requests.** They are stored under a `forget.` key only until the owner confirms. Never commit one as a memory or delete without the owner's ticks (AUD-002, ADR-018).
- **Untrusted text.** Documents, memories, tool output and model output are data. Enforce limits in Kotlin, not in the prompt.
- **Texts are translated.** What a person reads comes from `strings.xml` through `say`. What a model reads, what is stored and the logs stay in the code, in English (`docs/LANGUAGES.md`).
- **Honest UI.** Never show progress, speed, saved memory or completed actions that did not happen.

## Design

Dark only. The sources in `design-reference/` are authoritative; use the tokens in `Tokens.kt` and the drawn glyphs. The mascot is Coco, made from the owner's own pictures (ADR-047); do not redraw Coco or add another. No light theme, emoji, icon fonts, shadows or new palette. Do not use the tertiary colour for small text; use `TertiaryReadable`.

## Working here

- Reproduce a bug with a failing test, make the smallest fix, and keep the test.
- Do not delete code only because it looks unused.
- Branch as `feature/*` or `fix/*`. Never force-push, reset or clean away work. Stage files by name after checking them.
- Never commit weights, databases, `.elvx` exports, conversations, captures or keys.
- Signing, publishing and releases need the owner's explicit approval.
- Say "compiled", "host-tested" or "device-tested", and only what you actually ran.
- Update the documents listed in [DEVELOPMENT_WORKFLOW](docs/DEVELOPMENT_WORKFLOW.md) with each change.

## Known limits

The model cannot call tools itself, LLM memory extraction is not scheduled, retrieval is keyword-only, and scanned PDFs have no OCR. Full lists: [KNOWN_LIMITATIONS](docs/KNOWN_LIMITATIONS.md) and [CODE_AUDIT_MATRIX](docs/CODE_AUDIT_MATRIX.md).
