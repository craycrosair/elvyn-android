# Code Audit Matrix

Audit date: 2026-12-27. Scope: every file that is a candidate for version control, read in full except where a row says otherwise. Generated build output, the ignored `third_party/llama.cpp` checkout and Gradle caches are out of scope.

**How to read evidence.** "Reproduced" means a test was run and failed on the original source. "By reading" means the defect follows from the code but was not executed. Nothing here has been run on a device.

## Findings

### Critical

| ID | Finding | Evidence | State |
|---|---|---|---|
| AUD-001 | **Replies deadlocked.** `InferenceCoordinator.runSerializedStream` collected the native stream on the same single thread that native generation blocks. No token reached the UI until generation ended, any reply of more than about 64 events hung forever, and Stop could not free the thread. | Reproduced by `BlockingProducerStreamTest` (2 failures before, 2 passes after) | **FIXED** on host; needs a device run with a real model |

### High

| ID | Finding | Evidence | State |
|---|---|---|---|
| AUD-002 | Approving a "Forget …" suggestion saved and pinned that sentence as an identity memory and deleted nothing. Polite or multi-line requests were saved as memories at once, without review. | Reproduced: `ForgetDefectTest` (4 of 5 failed before, 0 after) | **FIXED** on host (ADR-018); needs a device run |
| AUD-003 | Chat-template control tokens could be injected. The whole prompt was tokenised with control tokens on, so `<\|im_end\|>` in a document, memory, earlier message or question ended the turn. `TextSafety.fenceUntrustedData` also missed closing tags in other cases and in the source name. | Reproduced: `elvyn_prompt_test` (44 injection checks failed before, 0 after) and `CommonCoreTest.fencedDataCannotCloseItsOwnBlock` | **FIXED** on host; needs a device run with a real model |
| AUD-005 | `KeystoreKeyManager.getOrCreateDatabaseKey` ignored a failed write and generated a new key when only half of the stored envelope existed. Either case makes the encrypted database permanently unreadable. | By reading | **FIXED**, compile-verified only; needs device testing |

### Medium

| ID | Finding | Evidence | State |
|---|---|---|---|
| AUD-004 | A GGUF file with deeply nested arrays overflowed the stack; `StackOverflowError` is not caught by `catch (Exception)`, so importing a hostile file crashed the app. | Reproduced; `GgufFuzzTest.deeplyNestedArraysAreRejectedInsteadOfOverflowingTheStack` | **FIXED** |
| AUD-006 | Settings lists used timestamp-based `LazyColumn` keys that can collide within one millisecond and crash, the same failure class as BUG-018. | By reading | **FIXED**, needs UI testing |
| AUD-007 | One invalid UTF-8 byte in the middle of native output collapses all later text into a single U+FFFD. | By reading | **FIXED** on host (`elvyn_reply_test`); needs a device run |
| AUD-008 | A cancel request that arrives before generation takes the native lock is cleared and lost. Cancelling only the collector during prefill does not stop native work. | By reading | **FIXED** on host (`NativeReplyStreamTest`, `elvyn_reply_test`); needs a device run |
| AUD-009 | Prompt overflow (native status 4) is reported as a completed, empty answer. | By reading | **FIXED** on host (`NativeReplyStreamTest`, `GenerationSessionControllerTest`, `TokenEstimateTest`); needs a device run |
| AUD-010 | Regenerate replays the old user turn and the old answer as context. Regenerating the first message appends instead of branching. | By reading | **FIXED** on host (`ChatTurnPlannerTest`): the new answer hangs under the stored question and the old turn stays out of the prompt; needs a device run |
| AUD-011 | `sendMessage` / `startGeneration` check then act, so a fast double send can store the user message twice. | By reading | **FIXED** on host (`GenerationSessionControllerTest`): a message claims its reply before anything is stored; needs a device run |
| AUD-012 | Document import reads the whole file before applying the 32 MiB cap, backup import has no cap, and `OutOfMemoryError` / `StackOverflowError` from PDFBox are not caught. | By reading | **FIXED** on host (`SafeFilesTest`, `DocumentParserTest`): files are read up to their limit and no further, and both errors become a message. PDF text stops at 4 million characters, with a note. |
| AUD-013 | Approving an agent tool runs it against the project that is active now, not the project that requested it. `delete_memory` ignores project scope. | By reading | **FIXED** on host (`AgentCoreTest`, `MemorySafetyTest`): a request remembers its project and the approval covers only that step, its arguments and that project. Requests left open by an older version expire. |
| AUD-014 | In Global scope `searchMessages(projectId = null)` applies no filter, so the UI search and the `search_conversations` tool return messages from every project. | By reading | **FIXED** on host (`SchemaMigrationTest`), as the owner decided (ADR-026): a search outside a project covers every chat and names the project of each result, on screen and for the tool. A project finds only its own chats. |
| AUD-015 | If factory reset is not fully clean, the app keeps a container whose database is closed. A refresh already in flight can also reopen it after the key was zeroed. | By reading | **FIXED**; the closed-database part has an instrumented test: a closed helper never opens the file again, the screen lets go of the old container before the reset, transfers are waited for, and the app starts fresh even after a reset with warnings. |
| AUD-016 | There is no back handling and the route is not saveable, so system Back from any screen leaves the app. | By reading | **FIXED** (`NavigationTest`): Back leads to the chat, and only there out of the app. The open screen survives a rotation, and so does text typed into the project and memory forms. The emulator run presses Back. |
| AUD-017 | Encrypted export reports success when `openOutputStream` returns null, so a user may believe a backup exists. | By reading | **FIXED** on host (`SafeFilesTest`): a backup is read back and compared before it counts as written. |
| AUD-018 | Deleting a project sets `project_id` to null on its conversations and messages, which moves private project content into Global scope. | By reading | **FIXED** on host (`SchemaMigrationTest`), as the owner decided (ADR-026): removing a project asks each time whether to keep or delete its chats. |
| AUD-019 | APK packaging excludes `META-INF/LICENSE*` and `NOTICE*`, and the app has no attribution screen. | By reading | **FIXED** (`LicensesTest`): Settings lists the open-source parts with their notices, from `assets/licenses.txt`. ELVYN's own licence is still the owner's decision. |

### Low

| ID | Finding | State |
|---|---|---|
| AUD-020 | `loadModel` stores override settings as defaults even if the load fails. | **FIXED**, compile-verified only: settings become the defaults after a successful load, never when restoring |
| AUD-021 | JNI robustness: a model can leak if an exception occurs between load and assignment, `NewString` results are not null-checked, and status and metrics calls block on the generation mutex. | **FIXED**, compile-verified only: the model is owned from the moment it loads, `NewString` and prompt copies are checked, is-loaded no longer waits for a reply. Metrics still wait, and are only read after one. |
| AUD-022 | Database: `createProject` performs two inserts without a transaction, FTS triggers delete by an unindexed id, `loadSources` is N+1, and memory search ignores `valid_until_ms`. FTS relies on implicit rowids, so never run `VACUUM`. | **FIXED** on host (`SchemaMigrationTest`): schema version 3 (ADR-022). |
| AUD-023 | Custom downloads without a digest have no completeness or free-space check and can leave `.part` files. The full URL, including any query string, is stored as the source label. Quarantine is never cleaned. | **FIXED** on host (`ResumableDownloadTest`): a download must be complete and fit, continues only when the file provably did not change, and unusable files are deleted at startup. Links are stored without query or sign-in data. |
| AUD-024 | Memory: supersede plus commit is not one transaction, import keeps `COMMITTED` and pinned status, and "I prefer / I hate / I live in" is committed as identity without review. | **FIXED** on host (`MemorySafetyTest`): approve and supersede are one transaction, and an import keeps newer versions and reports what it left out. Left as they are because they are the owner's choice: "I prefer …" is saved without review, and imported memories stay pinned. |
| AUD-025 | UI privacy: export passphrase is shown in plain text, conversation delete has no confirmation, copied text is not marked sensitive, and `FLAG_SECURE` is not set. | **FIXED in part**, compile-verified: the passphrase is hidden behind a Show button and kept from the keyboard's learning, and deleting a chat asks first. Marking copied text as sensitive and `FLAG_SECURE` (which also blocks your own screenshots) are the owner's choice. |
| AUD-026 | PBKDF2 default is 120,000 iterations, and the redirect allowlist accepts any `*.cloudfront.net` host. | **FIXED** on host (`SecurityCoreTest`): 600,000 iterations for new backups, older ones still open; `cloudfront.net` is off the redirect list. |
| AUD-027 | Composer drafts are saved with one unordered coroutine per keystroke, so an older draft can win. | **FIXED**, compile-verified only: one conflated writer |
| AUD-028 | `IncrementalMarkdownState.update` returns only frozen blocks if called twice with identical text. The caller's `remember` currently hides this. | **FIXED** on host (`MarkdownParserTest`) |
| AUD-029 | PDFs with only an empty user password are reported as encrypted. | **FIXED**: a PDF that opens without a password is read unless its author locked the text. The file check ran on the host; the text needs Android and is in the emulator self-test. |
| AUD-030 | The Gradle distribution had no pinned checksum. | **FIXED**: `distributionSha256Sum` added |
| AUD-031 | A failed smoke test writes no residency record. | **FIXED** on host (`InferenceCoreTest`) |
| AUD-036 | Only the letters a to z counted as words in memory, and vowel signs were cut out of search queries. In Malayalam or Hindi a second memory was dropped as a copy of the first, most words were not found in chats and documents, and Forget could treat two different words as the same. Found while fixing AUD-024. | **FIXED** on host (`MemorySafetyTest`, `SchemaMigrationTest`) |

### Informational

| ID | Finding | State |
|---|---|---|
| AUD-032 | Tools run only from UI actions; the model never proposes tool calls. Tier 1 memory extraction is queued but nothing drains the queue. | Documented (LIM-009, LIM-011) |
| AUD-033 | `ToolTile`, `ElvynHero`, several version-catalog entries (including WorkManager and Navigation) have no callers in app code. Kept on purpose. | Documented |
| AUD-034 | Older docs disagreed on test counts, paths and trim behaviour, and said there were no commits. | **FIXED** in this pass |
| AUD-035 | Suspicion cleared: a wrong key does not delete the database. SQLCipher 4.22.0's default corruption handler returns early for encrypted databases (checked in bytecode). | No issue |

**Totals:** 1 critical, 3 high, 15 medium, 12 low, 4 informational.

## File dispositions

Statuses: `REVIEWED_NO_ISSUES`, `REVIEWED_WITH_FINDINGS`, `FIXED` (at least one finding fixed; others may stay open), `NEEDS_TESTING`, `NOT_REVIEWED`, `GENERATED_OR_NON_SOURCE`.
`REVIEWED_NO_ISSUES` means reading found nothing to report. It is not proof of correctness.

| File | Component | Reviewed | Finding IDs | Action | Verification |
|---|---|---|---|---|---|
| `.github/ISSUE_TEMPLATE/bug_report.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `.github/workflows/ci.yml` | Repo | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `.gitignore` | Repo | REVIEWED_NO_ISSUES | - | None | Read |
| `AGENTS.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `CLAUDE.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `CONTRIBUTING.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `MAP.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `MASTER_PROMPT.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `README.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `app/build.gradle.kts` | :app | REVIEWED_WITH_FINDINGS | AUD-019 | Notices moved to an asset | Build |
| `app/proguard-rules.pro` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/AndroidManifest.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/kotlin/com/elvyn/app/ChatScreen.kt` | :app | REVIEWED_WITH_FINDINGS | AUD-025 | Delete asks first; a reply is followed while it grows | Compiles; emulator run |
| `app/src/main/kotlin/com/elvyn/app/ElvynApplication.kt` | :app | REVIEWED_NO_ISSUES | - | None | Compiles; no UI tests exist |
| `app/src/main/kotlin/com/elvyn/app/ElvynContainer.kt` | :app | REVIEWED_WITH_FINDINGS | AUD-013, 014, 032 | AUD-013 fixed | Compiles |
| `app/src/main/kotlin/com/elvyn/app/ElvynFactoryResetManager.kt` | :app | FIXED | AUD-015 | Fixed | Compiles; device pending |
| `app/src/main/kotlin/com/elvyn/app/GenerationSessionController.kt` | :app | FIXED | AUD-008, 009, 011 | Fixed | Host tests; device pending |
| `app/src/main/kotlin/com/elvyn/app/LibraryAndAgentScreens.kt` | :app | REVIEWED_NO_ISSUES | - | None | Compiles; no UI tests exist |
| `app/src/main/kotlin/com/elvyn/app/MainActivity.kt` | :app | FIXED | AUD-016 | Fixed | Host test for the rule; emulator run |
| `app/src/main/kotlin/com/elvyn/app/MainViewModel.kt` | :app | FIXED | AUD-010, 011, 012, 013, 015, 017, 020, 023, 027 | Fixed | Compiles; no UI test |
| `app/src/main/kotlin/com/elvyn/app/MarkdownRenderer.kt` | :app | FIXED | AUD-028 | Fixed | Host tests |
| `app/src/main/kotlin/com/elvyn/app/OnboardingScreen.kt` | :app | REVIEWED_NO_ISSUES | - | None | Compiles; no UI tests exist |
| `app/src/main/kotlin/com/elvyn/app/ProjectsAndMemoryScreens.kt` | :app | FIXED | AUD-025 | Fixed | Compiles |
| `app/src/main/kotlin/com/elvyn/app/SettingsScreen.kt` | :app | NEEDS_TESTING | AUD-006, 025 | Keys removed | Compiles; device pending |
| `app/src/main/kotlin/com/elvyn/app/SyntaxHighlighter.kt` | :app | REVIEWED_NO_ISSUES | - | None | Compiles; no UI tests exist |
| `app/src/main/res/drawable/ic_launcher_background.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/res/drawable/ic_launcher_foreground.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/res/drawable/ic_launcher_monochrome.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/res/mipmap-anydpi/ic_launcher.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/res/mipmap-anydpi/ic_launcher_round.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/res/values-v29/themes.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/res/values/strings.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/res/values/themes.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/res/xml/backup_rules.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/main/res/xml/data_extraction_rules.xml` | :app | REVIEWED_NO_ISSUES | - | None | Build |
| `app/src/test/kotlin/com/elvyn/app/MarkdownParserTest.kt` | :app | REVIEWED_NO_ISSUES | - | None | Host tests |
| `app/src/test/kotlin/com/elvyn/app/GenerationSessionControllerTest.kt` | :app | REVIEWED_NO_ISSUES | AUD-009 | Added | Host tests |
| `app/src/main/kotlin/com/elvyn/app/ChatTurnPlanner.kt` | :app | REVIEWED_NO_ISSUES | AUD-010 | Added | Host tests |
| `app/src/test/kotlin/com/elvyn/app/ChatTurnPlannerTest.kt` | :app | REVIEWED_NO_ISSUES | AUD-010 | Added | Host tests |
| `app/src/main/kotlin/com/elvyn/app/SaveMessages.kt` | :app | REVIEWED_NO_ISSUES | AUD-024 | Added | Host tests |
| `app/src/test/kotlin/com/elvyn/app/SaveMessagesTest.kt` | :app | REVIEWED_NO_ISSUES | AUD-024 | Added | Host tests |
| `app/src/main/kotlin/com/elvyn/app/SafeFiles.kt` | :app | REVIEWED_NO_ISSUES | AUD-012, 017 | Added | Host tests |
| `app/src/test/kotlin/com/elvyn/app/SafeFilesTest.kt` | :app | REVIEWED_NO_ISSUES | AUD-012, 017 | Added | Host tests |
| `app/src/test/kotlin/com/elvyn/app/NavigationTest.kt` | :app | REVIEWED_NO_ISSUES | AUD-016 | Added | Host tests |
| `app/src/main/kotlin/com/elvyn/app/LicensesScreen.kt` | :app | REVIEWED_NO_ISSUES | AUD-019 | Added | Host tests for the content |
| `app/src/main/assets/licenses.txt` | :app | REVIEWED_NO_ISSUES | AUD-019 | Added | Host tests |
| `app/src/test/kotlin/com/elvyn/app/LicensesTest.kt` | :app | REVIEWED_NO_ISSUES | AUD-019 | Added | Host tests |
| `app/src/main/kotlin/com/elvyn/app/ModelTransfers.kt` | :app | FIXED | BUG-054 | New: one transfer at a time, outside any screen | `ModelTransfersTest` |
| `app/src/main/kotlin/com/elvyn/app/TransferServices.kt` | :app | FIXED | BUG-054 | New: job, service and notification | Emulator run on four Android versions |
| `build.gradle.kts` | Build | REVIEWED_NO_ISSUES | - | None | Build |
| `core/agent/build.gradle.kts` | :core:agent | REVIEWED_NO_ISSUES | - | None | Build |
| `core/agent/src/main/kotlin/com/elvyn/core/agent/AgentTaskRunner.kt` | :core:agent | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/agent/src/main/kotlin/com/elvyn/core/agent/SkillsAndContext.kt` | :core:agent | REVIEWED_NO_ISSUES | AUD-003 | None needed; fixed in `:core:inference` and `:core:common` | Host tests |
| `core/agent/src/main/kotlin/com/elvyn/core/agent/ToolPolicyExecutor.kt` | :core:agent | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/agent/src/main/kotlin/com/elvyn/core/agent/ToolValidation.kt` | :core:agent | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/agent/src/test/kotlin/com/elvyn/core/agent/AgentCoreTest.kt` | :core:agent | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/agent/src/test/kotlin/com/elvyn/core/agent/AgentFuzzAndResumeTest.kt` | :core:agent | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/common/build.gradle.kts` | :core:common | REVIEWED_NO_ISSUES | - | None | Build |
| `core/common/src/main/kotlin/com/elvyn/core/common/DomainModels.kt` | :core:common | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/common/src/main/kotlin/com/elvyn/core/common/ElvynResult.kt` | :core:common | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/common/src/main/kotlin/com/elvyn/core/common/OfflinePolicy.kt` | :core:common | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/common/src/main/kotlin/com/elvyn/core/common/PlatformAbstractions.kt` | :core:common | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/common/src/main/kotlin/com/elvyn/core/common/TextSafety.kt` | :core:common | FIXED | AUD-003, 009 | Closing tags escaped in any case; token estimate follows real counts | Host tests |
| `core/common/src/test/kotlin/com/elvyn/core/common/CommonCoreTest.kt` | :core:common | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/common/src/test/kotlin/com/elvyn/core/common/TokenEstimateTest.kt` | :core:common | REVIEWED_NO_ISSUES | AUD-009 | Added | Host tests |
| `core/database/build.gradle.kts` | :core:database | REVIEWED_NO_ISSUES | - | None | Build |
| `core/database/consumer-rules.pro` | :core:database | REVIEWED_NO_ISSUES | - | None | Build |
| `core/database/src/androidTest/kotlin/com/elvyn/core/database/SqlCipherInstrumentedTest.kt` | :core:database | NEEDS_TESTING | - | None | Builds; not run since 3rd test was added |
| `core/database/src/main/kotlin/com/elvyn/core/database/ElvynDatabaseHelper.kt` | :core:database | FIXED | AUD-015, 022 | Fixed | Instrumented tests build |
| `core/database/src/main/kotlin/com/elvyn/core/database/ElvynDatabaseRepository.kt` | :core:database | REVIEWED_WITH_FINDINGS | AUD-014, 018, 022 | AUD-022 fixed | Instrumented tests build |
| `core/database/src/main/kotlin/com/elvyn/core/database/ElvynSchema.kt` | :core:database | REVIEWED_WITH_FINDINGS | AUD-018, 022 | AUD-022 fixed | Host tests on SQLite |
| `core/database/src/test/kotlin/com/elvyn/core/database/SchemaContractTest.kt` | :core:database | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/database/src/test/kotlin/com/elvyn/core/database/SchemaMigrationTest.kt` | :core:database | REVIEWED_NO_ISSUES | AUD-022 | Added | Host tests |
| `core/database/src/main/kotlin/com/elvyn/core/database/ElvynQueries.kt` | :core:database | REVIEWED_NO_ISSUES | AUD-014, 018 | Added | Host tests |
| `core/designsystem/build.gradle.kts` | :core:designsystem | REVIEWED_NO_ISSUES | - | None | Build |
| `core/designsystem/consumer-rules.pro` | :core:designsystem | REVIEWED_NO_ISSUES | - | None | Build |
| `core/designsystem/src/main/kotlin/com/elvyn/core/designsystem/Glyph.kt` | :core:designsystem | REVIEWED_NO_ISSUES | - | None | Compiles; no UI tests exist |
| `core/designsystem/src/main/kotlin/com/elvyn/core/designsystem/Theme.kt` | :core:designsystem | REVIEWED_WITH_FINDINGS | AUD-033 | None | Compiles |
| `core/designsystem/src/main/kotlin/com/elvyn/core/designsystem/Tokens.kt` | :core:designsystem | REVIEWED_NO_ISSUES | - | None | Compiles; no UI tests exist |
| `core/designsystem/src/main/kotlin/com/elvyn/core/designsystem/mascot/ElvynHero.kt` | :core:designsystem | REVIEWED_WITH_FINDINGS | AUD-033 | None | Compiles |
| `core/designsystem/src/main/kotlin/com/elvyn/core/designsystem/mascot/ElvynMascot.kt` | :core:designsystem | REVIEWED_NO_ISSUES | - | None | Compiles; no UI tests exist |
| `core/designsystem/src/main/kotlin/com/elvyn/core/designsystem/mascot/Halftone.kt` | :core:designsystem | REVIEWED_NO_ISSUES | - | None | Compiles; no UI tests exist |
| `core/designsystem/src/main/kotlin/com/elvyn/core/designsystem/mascot/MascotPath.kt` | :core:designsystem | REVIEWED_NO_ISSUES | - | None | Compiles; no UI tests exist |
| `core/documents/build.gradle.kts` | :core:documents | REVIEWED_NO_ISSUES | - | None | Build |
| `core/documents/consumer-rules.pro` | :core:documents | REVIEWED_NO_ISSUES | - | None | Build |
| `core/documents/src/main/kotlin/com/elvyn/core/documents/LocalDocumentParser.kt` | :core:documents | FIXED | AUD-012, 029 | Fixed | Host tests; PDF text needs Android |
| `core/documents/src/test/kotlin/com/elvyn/core/documents/DocumentParserTest.kt` | :core:documents | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/inference/build.gradle.kts` | :core:inference | REVIEWED_NO_ISSUES | - | None | Build |
| `core/inference/consumer-rules.pro` | :core:inference | REVIEWED_NO_ISSUES | - | None | Build |
| `core/inference/src/main/cpp/CMakeLists.txt` | :core:inference | REVIEWED_NO_ISSUES | - | None | Build |
| `core/inference/src/main/cpp/elvyn_llama.cpp` | :core:inference | FIXED | AUD-003, 007, 008, 009, 021 | Fixed; prompt building, cache and text repair moved out | Compiles for both ABIs; device pending |
| `core/inference/src/main/cpp/elvyn_prompt.cpp` | :core:inference | FIXED | AUD-003 | Added | Native host test; compiles for both ABIs; device pending |
| `core/inference/src/main/cpp/elvyn_prompt.h` | :core:inference | REVIEWED_NO_ISSUES | - | Added | Native host test |
| `core/inference/src/test/cpp/CMakeLists.txt` | :core:inference | REVIEWED_NO_ISSUES | - | Added | Native host test |
| `core/inference/src/test/cpp/elvyn_prompt_test.cpp` | :core:inference | REVIEWED_NO_ISSUES | AUD-003 | Added | Native host test |
| `core/inference/src/main/kotlin/com/elvyn/core/inference/InferenceContract.kt` | :core:inference | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/inference/src/main/kotlin/com/elvyn/core/inference/LlamaCppEngine.kt` | :core:inference | FIXED | AUD-001, 008, 009, 031 | Fixed | Host tests; device pending |
| `core/inference/src/main/kotlin/com/elvyn/core/inference/StopSequenceFilter.kt` | :core:inference | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/inference/src/main/kotlin/com/elvyn/core/inference/ThinkingTagParser.kt` | :core:inference | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/inference/src/test/kotlin/com/elvyn/core/inference/BlockingProducerStreamTest.kt` | :core:inference | REVIEWED_NO_ISSUES | AUD-001 | Added | Host tests |
| `core/inference/src/test/kotlin/com/elvyn/core/inference/InferenceCoreTest.kt` | :core:inference | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/inference/src/test/kotlin/com/elvyn/core/inference/ThinkingParserEdgeTest.kt` | :core:inference | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/inference/src/main/cpp/elvyn_reply.h` | :core:inference | REVIEWED_NO_ISSUES | AUD-007, 008 | Added | Native host test |
| `core/inference/src/test/cpp/elvyn_reply_test.cpp` | :core:inference | REVIEWED_NO_ISSUES | AUD-007, 008 | Added | Native host test |
| `core/inference/src/main/kotlin/com/elvyn/core/inference/NativeReplyStream.kt` | :core:inference | REVIEWED_NO_ISSUES | AUD-007, 008, 009 | Added | Host tests |
| `core/inference/src/test/kotlin/com/elvyn/core/inference/NativeReplyStreamTest.kt` | :core:inference | REVIEWED_NO_ISSUES | AUD-008, 009 | Added | Host tests |
| `core/inference/src/main/cpp/elvyn_cpu.cpp` | :core:inference | REVIEWED_NO_ISSUES | - | Added | Native host test on x86 and ARM |
| `core/inference/src/main/cpp/elvyn_cpu.h` | :core:inference | REVIEWED_NO_ISSUES | - | Added | Native host test |
| `core/inference/src/main/cpp/fast_cpu.cmake` | :core:inference | REVIEWED_NO_ISSUES | - | Added | Native host build |
| `core/inference/src/main/cpp/exports.map` | :core:inference | REVIEWED_NO_ISSUES | - | Added | Native host build |
| `core/inference/src/test/cpp/elvyn_cpu_test.cpp` | :core:inference | REVIEWED_NO_ISSUES | - | Added | Native host test |
| `core/inference/src/test/cpp/elvyn_cpu_test_main.c` | :core:inference | REVIEWED_NO_ISSUES | - | Added | Native host test |
| `core/inference/src/main/cpp/fast_exports.map` | :core:inference | REVIEWED_NO_ISSUES | - | Added | Native host build |
| `core/memory/build.gradle.kts` | :core:memory | REVIEWED_NO_ISSUES | - | None | Build |
| `core/memory/src/main/kotlin/com/elvyn/core/memory/MemoryContracts.kt` | :core:memory | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/memory/src/main/kotlin/com/elvyn/core/memory/MemoryEngine.kt` | :core:memory | FIXED | AUD-002, 024, 032 | AUD-002 fixed | Host tests |
| `core/memory/src/main/kotlin/com/elvyn/core/memory/Tier0DeterministicExtractor.kt` | :core:memory | FIXED | AUD-002, 024 | AUD-002 fixed | Host tests |
| `core/memory/src/main/kotlin/com/elvyn/core/memory/ForgetMatcher.kt` | :core:memory | REVIEWED_NO_ISSUES | AUD-002 | Added | Host tests |
| `core/memory/src/test/kotlin/com/elvyn/core/memory/ForgetDefectTest.kt` | :core:memory | REVIEWED_NO_ISSUES | AUD-002 | Added | Host tests |
| `core/memory/src/test/kotlin/com/elvyn/core/memory/ForgetRequestTest.kt` | :core:memory | REVIEWED_NO_ISSUES | AUD-002 | Added | Host tests |
| `core/agent/src/test/kotlin/com/elvyn/core/agent/ForgetPromptTest.kt` | :core:agent | REVIEWED_NO_ISSUES | AUD-002 | Added | Host tests |
| `core/memory/src/test/kotlin/com/elvyn/core/memory/InMemoryMemoryStore.kt` | :core:memory | REVIEWED_NO_ISSUES | - | Added | Host tests |
| `core/memory/src/test/kotlin/com/elvyn/core/memory/MemoryBenchmarkEvalTest.kt` | :core:memory | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/memory/src/test/kotlin/com/elvyn/core/memory/MemoryEvaluationTest.kt` | :core:memory | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/memory/src/test/kotlin/com/elvyn/core/memory/MemorySafetyTest.kt` | :core:memory | REVIEWED_NO_ISSUES | AUD-024, 036 | Added | Host tests |
| `core/models/build.gradle.kts` | :core:models | REVIEWED_NO_ISSUES | - | None | Build |
| `core/models/consumer-rules.pro` | :core:models | REVIEWED_NO_ISSUES | - | None | Build |
| `core/models/src/main/kotlin/com/elvyn/core/models/ElvynStorageLayout.kt` | :core:models | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/models/src/main/kotlin/com/elvyn/core/models/GgufMetadataParser.kt` | :core:models | FIXED | AUD-004 | Depth limit | Host tests |
| `core/models/src/main/kotlin/com/elvyn/core/models/ModelCatalog.kt` | :core:models | REVIEWED_NO_ISSUES | - | None | Host tests / build |
| `core/models/src/main/kotlin/com/elvyn/core/models/ModelStorageManager.kt` | :core:models | FIXED | AUD-023 | Fixed | Host tests cover the download |
| `core/models/src/test/kotlin/com/elvyn/core/models/GgufFuzzTest.kt` | :core:models | REVIEWED_NO_ISSUES | AUD-004 | Test added | Host tests |
| `core/models/src/test/kotlin/com/elvyn/core/models/GgufMetadataParserTest.kt` | :core:models | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/models/src/test/kotlin/com/elvyn/core/models/ModelCatalogTest.kt` | :core:models | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/models/src/test/kotlin/com/elvyn/core/models/StorageLayoutTest.kt` | :core:models | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/models/src/main/kotlin/com/elvyn/core/models/ResumableDownload.kt` | :core:models | REVIEWED_NO_ISSUES | AUD-023 | Added | Host tests |
| `core/models/src/test/kotlin/com/elvyn/core/models/ResumableDownloadTest.kt` | :core:models | REVIEWED_NO_ISSUES | AUD-023 | Added | Host tests |
| `core/security/build.gradle.kts` | :core:security | REVIEWED_NO_ISSUES | - | None | Build |
| `core/security/consumer-rules.pro` | :core:security | REVIEWED_NO_ISSUES | - | None | Build |
| `core/security/src/main/kotlin/com/elvyn/core/security/ExportCrypto.kt` | :core:security | FIXED | AUD-026 | Fixed | Host tests |
| `core/security/src/main/kotlin/com/elvyn/core/security/KeystoreKeyManager.kt` | :core:security | NEEDS_TESTING | AUD-005 | Fail closed | Compiles; device pending |
| `core/security/src/main/kotlin/com/elvyn/core/security/OfflineNetworkGate.kt` | :core:security | FIXED | AUD-026 | Fixed | Host tests; packet capture pending |
| `core/security/src/test/kotlin/com/elvyn/core/security/SecurityCoreTest.kt` | :core:security | REVIEWED_NO_ISSUES | - | None | Host tests |
| `core/security/src/test/kotlin/com/elvyn/core/security/SecurityHardeningTest.kt` | :core:security | REVIEWED_NO_ISSUES | - | None | Host tests |
| `design-reference/elvyn-design-reference-pack/README.md` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/app-icon-circle.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/app-icon-rounded.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/_contact-sheet.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-backup-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-check-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-chip-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-exit-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-files-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-link-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-lock-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-plus-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-pulse-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-qr-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-remote-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-settings-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-shield-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/glyphs/elvyn-wifi-symbolic.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/icon-adaptive-background.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/icon-adaptive-foreground.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/mascot-outline-currentColor.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/mascot-outline.svg` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/png/elvyn-app-icon-128.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/png/elvyn-app-icon-16.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/png/elvyn-app-icon-24.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/png/elvyn-app-icon-256.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/png/elvyn-app-icon-32.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/png/elvyn-app-icon-48.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/png/elvyn-app-icon-512.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/brand/png/elvyn-app-icon-64.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/guide/DESIGN_AND_QUALITY_GUIDE.md` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/INDEX.md` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/app-icon.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/backup.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/diagnostics.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/firmware-staged.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/firmware.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/first-run.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/hacking-open.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/hacking.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/home.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/moods.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/restore.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/screenshots/wifi.png` | Design pack | GENERATED_OR_NON_SOURCE | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/0006-companion-design-and-persona.md` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/Glyph.kt` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/Persona.kt` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/Theme.kt` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/Tokens.kt` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/ic_launcher_background.xml` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/ic_launcher_foreground.xml` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/mascot/ElvynHero.kt` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/mascot/ElvynMascot.kt` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/mascot/Halftone.kt` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/mascot/MascotPath.kt` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/source-reference/themes.xml` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/tokens/elvyn-gtk4-libadwaita.css` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/tokens/elvyn-tokens.css` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/tokens/elvyn-tokens.json` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/tools/contrast.py` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `design-reference/elvyn-design-reference-pack/tools/make_assets.py` | Design pack | REVIEWED_NO_ISSUES | - | None | Reference only; not compiled |
| `docs/ANDROID_LIFECYCLE.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/ARCHITECTURE.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/ASSET_AND_LICENSE_INVENTORY.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/BUGS.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/BUILD_AND_RELEASE.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/BUILD_PACK.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/CLAUDE_HANDOFF.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/CODE_AUDIT_MATRIX.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/DATABASE_AND_MEMORY.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/DATABASE_NOTES.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/DECISIONS.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/DEPENDENCY_INVENTORY.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/DESIGN_INTEGRATION.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/DEVELOPMENT_WORKFLOW.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/DEVICE_BENCHMARKS.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/HANDOFF.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/KNOWN_LIMITATIONS.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/MEMORY_SPEC.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/MODEL_LIFECYCLE.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/NATIVE_INFERENCE.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/NEXT_WORK.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/OPTIMIZATION_BASELINE.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/RELEASE_CHECKLIST.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/RESEARCH_LOG.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/SECURITY_AND_PRIVACY.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/SECURITY_MODEL.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/SOURCE_INPUTS.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/STATUS.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/STORAGE_ARCHITECTURE.md` | Docs | REVIEWED_NO_ISSUES | - | Written in this pass | Checked against source |
| `docs/TEST_MATRIX.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `docs/WORKLOG.md` | Docs | REVIEWED_NO_ISSUES | AUD-034 | Refreshed where stale | Read |
| `gradle.properties` | Build | REVIEWED_NO_ISSUES | - | None | Build |
| `gradle/libs.versions.toml` | Build | REVIEWED_WITH_FINDINGS | AUD-033 | None | Build |
| `gradle/wrapper/gradle-wrapper.jar` | Build | GENERATED_OR_NON_SOURCE | - | None | SHA-256 matches the official Gradle 9.5.0 wrapper |
| `gradle/wrapper/gradle-wrapper.properties` | Build | FIXED | AUD-030 | Checksum added | Wrapper runs |
| `gradlew` | Build | GENERATED_OR_NON_SOURCE | - | None | Stock Gradle script, skimmed |
| `gradlew.bat` | Build | GENERATED_OR_NON_SOURCE | - | None | Stock Gradle script, skimmed |
| `playbooks/BUILD.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `playbooks/DEBUGGING.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `playbooks/REGRESSION.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `playbooks/RELEASE.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `prompts/BUG_TRIAGE.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `prompts/RESUME.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `prompts/REVIEW.md` | Docs | REVIEWED_NO_ISSUES | - | Refreshed where stale | Read |
| `scripts/benchmark_device.sh` | Repo | NEEDS_TESTING | - | None | Needs a device |
| `scripts/bootstrap_native.sh` | Repo | REVIEWED_NO_ISSUES | - | Added | Run with and without an existing checkout |
| `scripts/native_host_tests.sh` | Repo | REVIEWED_NO_ISSUES | - | Added | Run locally and in CI |
| `scripts/static_checks.sh` | Repo | REVIEWED_NO_ISSUES | - | Added | Run locally |
| `settings.gradle.kts` | Build | REVIEWED_NO_ISSUES | - | None | Build |
| `third_party/llama.cpp.pin` | Repo | REVIEWED_NO_ISSUES | - | None | Read |
| `scripts/apk_size_report.py` | Repo | REVIEWED_NO_ISSUES | - | Added | Runs in CI |

**215 files:** 141 REVIEWED_NO_ISSUES, 44 GENERATED_OR_NON_SOURCE, 21 REVIEWED_WITH_FINDINGS, 6 NEEDS_TESTING, 3 FIXED. No file is `NOT_REVIEWED`.
