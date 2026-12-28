# ELVYN Architecture & Product Decision Records

### ADR-001 — Android shell & AGP 9 built-in Kotlin
- **Date:** 2026-12-26 | **Status:** Accepted
- **Decision:** Native Kotlin + Jetpack Compose (`compose-bom:2025.12.01`, SDK 36 aligned), AGP `9.3.1` with built-in Kotlin (no legacy `org.jetbrains.kotlin.android`), Gradle `9.5.0`, `compileSdk`/`targetSdk = 36`, `minSdk = 28`, explicit constructor DI (`ElvynContainer`).

### ADR-002 — Inference runtime pin
- **Date:** 2026-12-26 | **Status:** Accepted (pending device benchmark)
- **Decision:** `llama.cpp` tag `v1.2.0` (`7b923e60af99239b876f33c192b736623ab573cf`) statically linked into `libelvyn_llama.so` via C++20 JNI (`BUILD_SHARED_LIBS=OFF`, `GGML_BACKEND_DL=OFF`, `GGML_OPENMP=OFF`, `LLAMA_OPENSSL=OFF`, 16 KB page alignment linker flags). Single-flight mutex-serialized `InferenceCoordinator` unloads old context/model strictly before loading the next. UTF-16 JNI conversion (`GetStringChars` / `NewString`) used on both inputs and outputs.

### ADR-003 — CPU NEON/KleidiAI default backend
- **Date:** 2026-12-26 | **Status:** Accepted (pending device benchmark)
- **Decision:** `GGML_CPU_KLEIDIAI=ON` (`v1.32.0`) on `arm64-v8a` with runtime `getauxval` feature dispatch. Vulkan (`GGML_VULKAN=OFF`) and MediaTek NPU remain off until reproducible on-device benchmarks prove a benefit.

### ADR-004 — Curated model catalog (no bundled weights)
- **Date:** 2026-12-26 | **Status:** Accepted (pending device benchmark)
- **Decision:** `Qwen3.5-2B Q4_K_M` (primary candidate) and `Qwen3-1.7B Q4_K_M` (baseline) listed in `ModelCatalog` with live-verified HF LFS SHA-256 digests and Apache-2.0 licenses. Local SAF `.gguf` import works for any supported architecture. No weights bundled in APK.

### ADR-005 — Direct SQLCipher 4.22.0 + FTS5 without Room
- **Date:** 2026-12-26 | **Status:** Accepted (pending device verification)
- **Decision:** Use `net.zetetic:sqlcipher-android:4.22.0` directly via `ElvynDatabaseHelper` + `ElvynDatabaseRepository` instead of Room + KSP. Use `setWriteAheadLoggingEnabled(true)`, `db.setForeignKeyConstraintsEnabled(true)`, `db.rawQuery("PRAGMA secure_delete = ON;", emptyArray())`, cascade-safe `upsertById`, and retained `dbKey` cleared on `close()`. Vector retrieval (`sqlite-vec`) deferred until ARM64+SQLCipher compatibility and recall gain are proven.

### ADR-006 — Eight-layer persistent memory & Android Keystore wrapping
- **Date:** 2026-12-26 | **Status:** Accepted
- **Decision:** Pure-JVM `:core:memory` with Layers 1..7 + Layer 8 temporal fields, Tier 0 deterministic extraction with prompt-injection guards, conflict/identity/decision routing to `PENDING_REVIEW`, immutable revisions, and provenance. DB passphrase wrapped via Android Keystore AES-256-GCM (synchronous `.commit()`, zero deprecated `androidx.security:security-crypto`). Export backups use PBKDF2-HMAC-SHA256 + AES-256-GCM (`ELVX` envelope).

### ADR-007 — Centralized offline network boundary
- **Date:** 2026-12-26 | **Status:** Accepted
- **Decision:** Strict Offline Mode defaults to `true` and persists in encrypted `app_settings`. Only `ModelStorageManager` receives `OfflineNetworkGate`; outbound HTTPS (including HTTP redirects via `openRedirectHttpsGet`) requires a single-host expiring `DownloadConsentToken`. Cleartext traffic disabled in manifest.

### ADR-008 — Original ELVYN Design System Integration & WCAG AA Contrast Fix (supersedes temporary placeholder)
- **Date:** 2026-12-26 | **Status:** Accepted (code-ported; device visual parity pending)
- **Decision:** Replaced temporary neutral placeholder with authoritative `elvyn-design-reference-pack` tokens, rim-lit surfaces (no shadows), verbatim `MascotPath`/`Halftone`/`ElvynMascot`/`ElvynHero`, AI-domain `ElvynPersona`, 14 original + 10 matching 24-unit/1.9-stroke line glyphs (`Glyph.kt`), and adaptive launcher icon vectors. Added `Elvyn.TertiaryReadable = #84889B` (WCAG AA >= 4.83:1 across Background/Surface/SurfaceHigh) for small labels/footnotes instead of `#656879` (3.58/3.34/3.08:1, kept for decorative/disabled chrome only). Removed `material-icons-extended`.

### ADR-009 — Release R8 Minification & Packaging Hardening
- **Date:** 2026-12-26 | **Status:** Accepted (release signing pending owner approval)
- **Decision:** Enable `isMinifyEnabled = true`, `isShrinkResources = true`, `ndk { debugSymbolLevel = "SYMBOL_TABLE" }`, and exclude dead `org/bouncycastle/pqc/**` lookup tables (4.15 MB) pulled transitively by `pdfbox-android`. Maintain explicit ProGuard keep rules for JNI, SQLCipher, PDFBox, `kotlinx.serialization`, and `AndroidViewModel(Application)`. Keep release build unsigned until owner approves signing.

### ADR-010 — Process-Scoped Model Residency & No Idle Keepalive Foreground Service
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested; device verification pending)
- **Decision:** Keep the loaded `llama.cpp` model resident inside the application process across navigation, Activity recreation, and ordinary app backgrounding (`READY_RESIDENT` <-> `BACKGROUND_RESIDENT`) using `ActivityLifecycleCallbacks`, with **zero** idle-unload timers and **zero** automatic unload on `onTrimMemory`. Do **not** add a `specialUse`/`dataSync`/fake-media foreground service to pin idle weights in RAM: Android 14–16 restrict background FGS starts and enforce strict `dataSync` (6h/24h) and `shortService` (~3 min) timeouts, and no FGS guarantees immunity from LMK under memory pressure. Instead persist `ModelResidencyRecord` (`pid`, `cleanUnload`) so OS process termination is honestly detected as `EVICTED_BY_SYSTEM` with one-tap **Restore**.

### ADR-011 — Native Multi-Turn Templating, Prefix KV-Cache Reuse & Performance Profiles
- **Date:** 2026-12-27 | **Status:** Accepted (compiled; device benchmark pending)
- **Decision:** Pass structured role/content arrays via `nativeGenerateMessages` (`jobjectArray`) so GGUF embedded templates format real multi-turn chats without JSON escaping overhead. Reuse KV prefix tokens via `llama_memory_seq_rm` verified against `pos_min == 0` / `pos_max`, falling back cleanly to `llama_memory_clear` on hybrid/recurrent architectures (`qwen35`). Expose `PERFORMANCE`, `BALANCED`, and `EFFICIENCY` profiles configuring real threads/batch/ubatch/context/`Q8_0` KV cache (with safe automatic `F16` fallback). Detect ARM64 big/little cores via `/sys/devices/system/cpu/*/cpufreq/cpuinfo_max_freq`; keep Vulkan and NPU explicitly disabled/unclaimed until benchmarked.

### ADR-012 — Async Cold Startup & Frame-Synchronized Incremental Markdown
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested; device startup/jank benchmark pending)
- **Decision:** Initialize `ElvynContainer` (Keystore/SQLCipher/migration/recovery) asynchronously on `Dispatchers.IO` and load `libelvyn_llama.so` lazily so Compose renders frame 1 immediately without flash (`onboardingCompleted: Boolean? = null`). Own generation in process-scoped `GenerationSessionController` with periodic DB checkpointing, draining dirty buffers inside `withFrameNanos` (60/90/120 Hz adaptive), freezing completed Markdown blocks via `IncrementalMarkdownState`, and highlighting code off-main-thread via `SyntaxHighlighter`.

### ADR-013 — Self-Contained Storage Layout, Backup Exclusions, Factory Reset & Uninstall Semantics
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested; device reset verification pending)
- **Decision:** Root ELVYN-owned files under `filesDir/elvyn/{models/{installed,downloads,quarantine},database,configuration,memory,documents,cache,logs,temporary,backups}` with non-destructive migration from legacy `filesDir/models`. Exclude `database`, `sharedpref`, `file`, `root`, and `external` in both `backup_rules.xml` and `data_extraction_rules.xml`. Provide `ElvynFactoryResetManager` requiring typed `RESET` confirmation, revoking persisted SAF grants, wiping owned roots/DB/WAL/SHM/prefs, and synchronously destroying the Keystore DB key (`.commit()` + `deleteEntry`). Document Android uninstall honestly as OS-managed removal of app-specific storage with no fake uninstall callback or forensic flash-erasure claims.

### ADR-014 — Release Gate: PID-Reuse Proof, FTS5 Rowid-Safe Migrations & Zero Unused Permissions
- **Date:** 2026-12-27 | **Status:** Accepted (host-verified; device execution pending)
- **Decision:** Never rely on OS PID equality to infer process continuity across restarts; persist a per-process UUID (`processInstanceId`). Rebuilding SQLite tables linked to FTS5 virtual tables must preserve `rowid`s, rebuild the FTS5 index, run inside an explicit transaction, and pass `PRAGMA foreign_key_check`. Omit unused `work-runtime-ktx` from `:app` until `LIM-009` needs scheduled background work so the release APK carries zero unnecessary `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, or `FOREGROUND_SERVICE` permissions or boot receivers.

### ADR-015 — Native Producer Isolation, Fail-Closed Key Storage & Tracked Design Sources
- **Date:** 2026-12-27 | **Status:** Accepted (host-verified; device execution pending)
- **Decision:** (1) Only the token producer runs on the native inference thread; collectors never do, because generation blocks that thread. (2) The app refuses to start rather than replace an incomplete database key envelope, since replacing it destroys access to existing data. (3) `design-reference/` is tracked in Git because it is the authoritative visual source and a clone would otherwise be incomplete; it is still never packaged. (4) llama.cpp stays an external pinned checkout, fetched by `scripts/bootstrap_native.sh`, not a submodule or vendored copy.
- **Not decided:** the project licence. The owner has not chosen one.

### ADR-016 — Public Source Repository
- **Date:** 2026-12-27 | **Status:** Accepted (owner decision)
- **Decision:** `craycrosair/elvyn-android` was created private and made public the same day at the owner's request. This covers source visibility only. It does not grant a licence or approve signing, app distribution or a release.

### ADR-017 — Control Tokens Only From Template Text
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested; device verification pending)
- **Decision:** Tokenise the rendered prompt part by part, using the marks llama.cpp's template engine keeps, and recognise control tokens only in template text. llama.cpp's own server does the same. Rejected: removing or rewriting control-token text, which would alter documents that legitimately discuss it and needs a list per model.
- **Consequences:** A control token typed by the user, or placed in project instructions or a custom system prompt, is now ordinary text. Tokens can split differently where template and message text meet (seen with SmolLM3), with the same text and turns. On the non-Jinja fallback, spaces at the edges of a message are kept where a built-in template would trim them.

### ADR-018 — Forget Lists Matches and the Owner Confirms
- **Date:** 2026-12-27 | **Status:** Accepted (owner approved the design; host-tested, device verification pending)
- **Decision:** A request to forget shows the memories it may mean, and only what the owner ticks is deleted, permanently. Identical wording starts ticked; similar wording is listed unticked. A request reaches Global memories and its own project, never another project. Chats keep their text.
- **Rejected:** deleting on an exact key match (misses almost every reworded request, and one "Remember …" can be stored twice), deleting whatever keyword search finds ("I live in Kochi" also finds "my sister lives in Kochi"), and letting the model choose.
- **Consequences:** No schema change: the `forget.` entity key marks a request, and it is removed when confirmed or cancelled because it repeats the fact. Entries that earlier versions saved by mistake return to review; those also offer "Keep as a memory", since the owner may have edited them.

### ADR-019 — Work Modes With Their Own Models
- **Date:** 2026-12-27 | **Status:** Accepted (owner chose the modes and models; device verification pending)
- **Decision:** A chat can have a mode: Everyday (Qwen3.5-4B), Coding (Granite-4.1-3B) or Pentest (Qwen3.5-4B-Uncensored), all Q4_K_M and Apache-2.0. The mode is fixed once the chat has messages and lives in `GenerationSettings.workMode`, so the database schema is unchanged. Mode instructions are added after the base prompt, never instead of it, so the untrusted-data rule holds in every mode.
- **A mode never answers with another model.** If its model is missing, the app offers the download and keeps the draft.
- **Limits:** a mode raises the reply time limit from two to ten minutes, because an estimated 4 tokens a second would otherwise cut long replies. Coding and Pentest lower the temperature. Everything else follows the user's defaults.
- **Rejected:** MiniCPM5-2B (needs long thinking and loops when quantised), Qwen2.5-Coder-3B (research-only licence), Qwen2.5-Coder-7B (too large for comfort on the target phone). Evidence is in RESEARCH_LOG R-20261227-01.

### ADR-020 — Read Only What Is New In A Chat
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested; device verification pending). Extends ADR-011.
- **Decision:** Keep snapshots of the recurrent state for models that cannot drop part of what they have read, and keep the beginning of the prompt the same from one message to the next. Text chosen for one message moves out of the system prompt into that message. It stays fenced, and the untrusted-data rule stays in the system prompt.
- **Why:** Qwen3.5 read the whole chat again for every message, so the wait before the first word grew with the chat. Retrieved memories in the system prompt caused the same on every model whenever they changed.
- **Cost:** two snapshots in RAM, 105 MB together for Qwen3.5-4B, on top of the 2.7 GB model. Granite needs none. `scripts/check_mode_models.sh` prints the size.
- **Rejected:** another Everyday model (the owner chose this one), and saving snapshots to storage (writes private data to disk for little gain).

### ADR-021 — One Answer At A Time, Ten Minutes For Every Chat
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested; device verification pending). Extends ADR-019.
- **Decision:** A message claims the next reply before anything is stored. Regenerate adds a second answer under the same question instead of storing the question again. Every chat gets the ten minutes that ADR-019 gave to modes, because a 4B model is just as slow without one. Text of a reply the user stopped counts as part of the chat.
- **Consequences:** The old answer stays in the database beside the new one and is not shown. A message in a project's chat always belongs to that project, also when the chat was opened from the overview.

### ADR-022 — Schema Version 3
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested on plain SQLite; device verification pending). Extends ADR-005.
- **Decision:** Search rows are found by rowid, child tables have the indexes that deletes need, and an approval stores its project. New installs run the version 2 statements and then the same migration as an upgrade, so there is only one way to reach version 3.
- **Why:** SQLite cannot look up an unindexed column of a search table, so each autosave of a reply read the whole index. On the host with 20,000 messages an autosave took 9.8 ms and now takes 0.15 ms; deleting a chat of 100 messages took 1.7 s and now takes 2 ms.
- **Consequences:** Rowids tie a row to its search entry even more firmly than before: never run `VACUUM`, and keep rowids in every migration. Approvals that were open before the upgrade expire, because nothing records which project they were for.

### ADR-023 — One APK For Each Processor Type
- **Date:** 2026-12-27 | **Status:** Accepted (measured in CI; device verification pending). Extends ADR-002.
- **Decision:** The default build makes `app-arm64-v8a-…` for phones and `app-x86_64-…` for emulators instead of one APK with both. `libelvyn_llama.so` exports only what others call, uses link-time optimisation and holds its own C++ runtime. R8 may drop PDFBox code that nothing reaches.
- **Why:** 13.6 MB of the 32.9 MB APK was native code that no phone runs, and the engine exported 10,139 functions, which kept unused code in it.
- **Consequences:** Paths of built APKs change. `-Pelvyn.abis=<one>` still makes a single `app-debug.apk` or `app-release-unsigned.apk`. The smaller engine is as fast as before: with Qwen3 1.7B and Qwen3.5 2B on an ARM and an x86 server, three runs of each build differ less from each other than from run to run. R8 cannot see classes that PDFBox creates by name, so its rules are checked by reading real PDFs in the emulator self-test.
- **Rejected:** Compressing native libraries inside the APK (smaller download, but Android then stores them twice), fewer languages (loses system translations), leaving out model types or PDF character maps (loses features).

### ADR-024 — A Second Copy Of The Maths For Newer Phones
- **Date:** 2026-12-27 | **Status:** Accepted (tested on ARM in CI; device verification pending). Extends ADR-003.
- **Decision:** Ship ggml's processor code twice for phones and choose at start by what Android reports. The slow copy stays the fallback. KleidiAI is only in the fast copy, because its routines need the same instructions.
- **Why:** The engine was compiled for the oldest 64-bit ARM processors. On an ARM server (Neoverse N2, 4 threads) Qwen3 1.7B Q4_K_M read 40 tokens a second and wrote 26; with the fast copy it reads 134 to 141 and writes 43 to 47. Qwen3.5 2B went from 35 and 23 to 123 and 34 to 36. These are not phone numbers. It costs 1.3 MB: the phone APK grows from 14,158,098 to 15,452,510 bytes.
- **Rejected:** Dropping old phones (loses users for no gain), and a third copy with matrix instructions (same speed for the catalog's models in the same test, more than 1 MB larger). KleidiAI was tested without: writing fell to 32 tokens a second, so it stays.

### ADR-025 — Read The Reply Before The Next Message Comes
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested; phone pending). Extends ADR-020.
- **Decision:** After a reply, the engine reads the chat up to the place where the next message will begin. A next message in the same chat waits for the rest of that work, because it needs the same text. A message in another chat, Stop, loading, unloading and factory reset end it. The Efficiency profile does not do it.
- **Why:** Templates write a past reply differently from how it was generated (Qwen drops the empty thinking block), so each follow-up first read the whole last reply again: 325 of 399 tokens in the emulator test. The text is the same, so answers do not change.
- **Cost:** The same work happens earlier. It is wasted once per chat, after the last reply.
- **Rejected:** Keeping the thinking block in the history (another prompt than the model was trained on), and shifting stored positions (not possible for the recurrent layers of Qwen3.5).

### ADR-026 — What Crosses A Project's Border
- **Date:** 2026-12-27 | **Status:** Accepted by the owner (host-tested; phone pending).
- **Decision:** A search outside any project finds chats of every project and names the project of each result. Removing a project asks each time whether to keep or delete its chats; there is no default and no remembered answer.
- **Why:** The overview is where the owner looks for something without knowing its project. Before, results did not say where they came from (AUD-014), and removing a project moved its chats to Global without a word (AUD-018).
- **Consequences:** In Global scope the `search_conversations` tool can bring text of a project into a chat outside it, labelled with the project's name. Memories and documents of a project stay inside it.
- **Rejected:** Hiding project chats outside their project (they would be hard to find again), and always deleting or always keeping the chats.

### ADR-031 — A Download Belongs To The User, Not To A Screen
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested, emulator in CI; phone pending). Changes BUG-031 and the rule of having no background service, for model transfers only.
- **Decision:** `ModelTransfers` runs one transfer in the process scope and stores a download until it is finished or the user cancels it. On Android 14 and later a user-initiated data transfer job keeps the app working. Android 9 to 13, and imports of local files on every version, use a `dataSync` foreground service. A lost connection or a busy server is tried again by itself; a missing file, a full disk or a wrong digest is reported at once.
- **Why:** Android freezes, cuts off or closes an app that is not on screen, so a download of several GB failed as soon as the user opened another app (BUG-054). A user-initiated job may run for many hours and Android starts it again after a lost connection. The `dataSync` service is limited to six hours a day from Android 15, and there it only imports local files.
- **Network rules stay:** Only a download that the user started and has not cancelled may connect. Every attempt gets a new pass for the same host that ends with the attempt; host, HTTPS, redirect and digest checks are unchanged. No other code gets the job or the service.
- **What the user sees:** A notification with progress and Cancel. Android 13 and later ask once whether ELVYN may show notifications; the download runs either way. The name of the model stays off a locked screen.
- **Consequences:** Five more permissions, none of which gives access to personal data: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `RUN_USER_INITIATED_JOBS`, `POST_NOTIFICATIONS`, `WAKE_LOCK`. An import that is killed has to be started again, because the right to read the picked file ends with the app.
- **After a killed process:** Android puts the job of a killed process back as ready, but looks at it again only when something else happens (`JobSchedulerService.onJobCompletedLocked` in the source of Android 14, unchanged in 16). It is luck whether that is after five seconds or an hour. A second job with a timer does not solve it, because that timer does not wake the phone and is put back by 2, 15 and then 60 minutes while the screen is off. So an alarm looks once a minute while a download runs (`RestartReceiver`). When nothing runs, it schedules a second, ordinary job, which Android starts right away and which continues the download for about ten minutes at a time. When the app is opened, the user's own job takes over again. The alarm stops when the download is over, gives up for now or waits for a connection.
- **Rejected:** WorkManager (brings a boot receiver, other receivers and a database for one job), Android's DownloadManager (would connect outside `OfflineNetworkGate` and write outside private storage), and asking to be excluded from battery optimisation.
