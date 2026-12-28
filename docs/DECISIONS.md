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

### ADR-027 — Measure Which Cores Are Fastest, And Give Way To Heat
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested; phone pending). Extends ADR-003.
- **Decision:** `SpeedTuner` tries each choice of cores for a few tokens of a real reply, keeps the fastest and tries another now and then. More threads must be 5 percent faster to be used. `CoreRunner` keeps one thread pool per choice alive and hands it to llama.cpp. Reading and writing are tuned apart. At Android's thermal status "severe" only two threads work, at "critical" the reply ends and keeps its text, and from "moderate" on nothing is read ahead. The engine's fast copy of the weights cannot leave memory, so a phone with little free memory loads without it, which is slower and safe. A model that would fill more than 65 percent of the phone's memory is refused before the loaded one is given up.
- **Why:** The best number of threads depends on the phone, the model and its temperature, and nobody can know it beforehand: the target phone has two fast and six slow cores that share one slow memory. Without a pool, ggml starts and ends its threads for every token.
- **Consequences:** The "Threads" setting is the most threads allowed. The defaults rise to 6 (Balanced) and 8 (Performance); an 8-core phone gets at most 7. Trying costs under 4 percent of a long reply in the host test. The text of a reply does not depend on the choice. If the processor library offers no pools, the old way is used.
- **Rejected:** A fixed table of phones (needs measurements nobody has), and a benchmark at every load (seconds of waiting and heat).

### ADR-028 — Ways To Go Faster That Were Tried And Left Out
- **Date:** 2026-12-27 | **Status:** Accepted for llama.cpp v1.2.0; look again when the pin moves.
- **Limit:** Writing one token reads the whole model from memory. The target phone's LPDDR4X memory moves about 34 GB a second at best, so a 2.74 GB model cannot write more than about 12 tokens a second there, whatever the software does. Real numbers will be lower.
- **Guessing ahead (speculative decoding):** slower on a 4-core ARM server with the app's maths. Everyday (Qwen3.5 4B) 15.9 tokens a second alone and 9.1 to 14.0 with its own draft layers or DFlash; Pentest 16.2 and 14.8; Coding (Granite) 20.5 and 14.9 with a 350M helper. Repeating earlier text (n-grams) changed nothing. A phone waits more for memory, so it may differ there, but nothing shows that yet.
- **Graphics chip (Vulkan):** a public report for llama.cpp on the same Mali-G610 has it several times slower than the processor. **AI chip (NPU):** Google's list of supported MediaTek chips does not have this one.
- **Matrix instructions (i8mm):** no gain for the catalog's models in the same test.

### ADR-029 — Models That Use A Part Of Themselves For Each Word
- **Date:** 2026-12-27 | **Status:** Accepted for the catalog; using them in the modes is the owner's choice and still open.
- **Decision:** Add Ling 3.0 Tiny (inclusionAI's own file) and its version with refusals removed. Each has 7.9B weights, of which 1.3B work on one word. The mode defaults stay as they are.
- **Why:** The limit in ADR-028 is memory traffic, and only fewer weights per word lower it. On the 4-core ARM server, with the app's maths, settings and 12 prompts of the three modes, 4 threads: Everyday writes 15.9 and reads 47 tokens a second, Coding 20.5 and 60, Pentest 16.2 and 49, Ling Tiny 41.3 and 103, Ling Tiny Uncensored 42.3 and 104. With 2 threads Ling Tiny writes 26.7 and Everyday 9.0. These are not phone numbers.
- **Cost:** 4.8 GB instead of 2.1 to 2.7 GB on storage and in memory. When the phone has too little free memory for the fast copy, the file alone is used (ADR-027), which was 24 percent slower on the server. In OVHaiLLM's comparison Ling Tiny is better than Qwen3.5 4B at code (HumanEval+ 92.0 to 83.4) and instructions (IFBench 57.3 to 49.7), and worse at science questions (GPQA 68.7 to 75.8) and multilingual maths (MGSM 73.7 to 88.8).
- **Rejected:** Bienenelfe-Mini (as fast, 5.4 GB; its maker says it is solely for research and must not go into products). Granite 4.0 H Tiny (34.8 and 74; follows instructions much worse, IFBench 14.3). Ternary Bonsai 2 4B with maths written for it (23.5 against 15.6 in a plain benchmark, 1.2 GB): a smaller gain for much more code. It stays an option for phones with little memory.

### ADR-030 — An Own Sampler With The Same Choices
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested; phone pending).
- **Decision:** `elvyn::Sampler` applies the repeat penalty to the last 64 tokens directly, finds the best 40 scores in one pass and leaves top-p, min-p, temperature and the draw to llama.cpp.
- **Why:** llama.cpp v1.2.0 looks up every token of the vocabulary in a hash table to find those 64, for each token it writes. With 250,000 tokens that takes 1.4 ms on an x86 server and one pass takes 0.12 ms. It did not matter at 5 tokens a second and does with a model that writes 25.
- **Consequences:** The same seed gives the same reply as before. A test compares both for six settings.

### ADR-031 — A Download Belongs To The User, Not To A Screen
- **Date:** 2026-12-27 | **Status:** Accepted (host-tested, emulator in CI; phone pending). Changes BUG-031 and the rule of having no background service, for model transfers only.
- **Decision:** `ModelTransfers` runs one transfer in the process scope and stores a download until it is finished or the user cancels it. On Android 14 and later a user-initiated data transfer job keeps the app working. Android 9 to 13, and imports of local files on every version, use a `dataSync` foreground service. A lost connection or a busy server is tried again by itself; a missing file, a full disk or a wrong digest is reported at once.
- **Why:** Android freezes, cuts off or closes an app that is not on screen, so a download of several GB failed as soon as the user opened another app (BUG-054). A user-initiated job may run for many hours and Android starts it again after a lost connection. The `dataSync` service is limited to six hours a day from Android 15, and there it only imports local files.
- **Network rules stay:** Only a download that the user started and has not cancelled may connect. Every attempt gets a new pass for the same host that ends with the attempt; host, HTTPS, redirect and digest checks are unchanged. No other code gets the job or the service.
- **What the user sees:** A notification with progress and Cancel. Android 13 and later ask once whether ELVYN may show notifications; the download runs either way. The name of the model stays off a locked screen.
- **Consequences:** Five more permissions, none of which gives access to personal data: `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `RUN_USER_INITIATED_JOBS`, `POST_NOTIFICATIONS`, `WAKE_LOCK`. An import that is killed has to be started again, because the right to read the picked file ends with the app.
- **After a killed process:** Android puts the job of a killed process back as ready, but looks at it again only when something else happens (`JobSchedulerService.onJobCompletedLocked` in the source of Android 14, unchanged in 16). It is luck whether that is after five seconds or an hour. A second job with a timer does not solve it, because that timer does not wake the phone and is put back by 2, 15 and then 60 minutes while the screen is off. So an alarm looks once a minute while a download runs (`RestartReceiver`). When nothing runs, it schedules a second, ordinary job, which Android starts right away and which continues the download for about ten minutes at a time. When the app is opened, the user's own job takes over again. The alarm stops when the download is over, gives up for now or waits for a connection.
- **Rejected:** WorkManager (brings a boot receiver, other receivers and a database for one job), Android's DownloadManager (would connect outside `OfflineNetworkGate` and write outside private storage), and asking to be excluded from battery optimisation.

### ADR-032 — One Memory Rule, And A Model That Fits The Phone
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested; phone pending). Extends ADR-019 and ADR-027.
- **Decision:** `ModelFit` in `:core:common` is the only rule for what a phone can load. The loader, the Library, the introduction, the download question and the work modes all ask it. Each mode keeps its default model wherever that loads. A phone that cannot load it gets the best smaller model for the same work (`WorkModes.standIns`). A model the user chose always wins. A download that is too big says so first and stays possible.
- **Android 17:** it can limit the memory of one app, by the size of the phone's memory ("Memory Limiter"). Only memory that cannot be read again from a file counts, which is the engine's fast copy and not the model file. From Android 17 on, the copy is made only while the total stays below 90 percent of the platform's default limit.
- **After Android closed ELVYN:** the app reads why (`ApplicationExitInfo`, Android 11 and later) and says it. If memory was the reason and the model had its fast copy, that model loads without it for a week.
- **Why:** The Library assumed 12 GB on every phone, so it called models comfortable that the loader refused after a download of several GB (BUG-055).
- **Consequences:** On a 12 GB phone nothing changes. A 4 GB phone uses a smaller model in each mode (ADR-034). The limits in `PhoneMemory.appLimit` are the platform's defaults: a maker can set others or none, and no call tells which.
- **Rejected:** Asking Android's `largeMemoryClass` (it covers the Java heap only), and hiding models that are too big (the user may know better).

### ADR-043 — Passing A Model On Without The Internet
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested; both ends of the file on the emulator in CI; two phones pending).
- **Decision:** "Send to a friend" beside an installed model opens Android's share sheet with the file, so Quick Share or a cable can carry the gigabytes. On the other phone the file is shared to this app or picked in Library. The app works out its SHA-256 and compares it with the catalog. A match gets its name, publisher and licence from the catalog and counts as checked; anything else stays marked as unknown. A file that is on the phone already is not kept twice.
- **Licence:** Only catalog models under Apache 2.0, and only the original file. A text with the source and the full licence goes along, because the licence asks for that. Models under MIT need the copyright line of their makers, which the catalog does not hold, and Llama and Gemma models have terms of their own, so these get no button.
- **Safety:** Another app can read only the one file, and only after the user picked that app. Models are not secret; chats and memories lie in other folders, which are never lent.
- **Rejected:** A transfer of our own over Wi-Fi or Bluetooth (permissions, and Android has a good one).

### ADR-044 — Plain Words First, Technical Facts One Tap Away
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested; not seen on a phone).
- **Decision:** The screens say what a thing does for the reader ("Reading your message", "Free the memory"). Facts for people who build or test, such as the engine, the cache type and the SHA-256, stay in the app under "Show details" on the same card. Nothing was taken out.
- **Sizes:** In GB and MB of 1000, as Android's settings show them, so that "2.7 GB" here and there mean the same.
- **Honesty:** Limits are still said: a model that nobody could check says so, and a deleted memory comes with the note about the storage chip.
- **Kept:** Labels that go to a model or into the database are as before, so prompts, saved chats and backups do not change.
- **Check:** `scripts/plain_words.py` fails when a technical word comes back on a screen.

### ADR-048 — Coco Turns With The Phone
- **Date:** 2026-12-28 | **Status:** Accepted (the owner's words: "Add depth, then build"; host-tested; emulator in CI; phone pending). Adds to ADR-047.
- **Decision:** Each picture of Coco has a small map of how near its parts are (33 by 33 bytes, `res/raw/coco_depth_*`). When the phone tilts, `CocoSheet` moves the near parts, such as the fringe, further than the far ones, such as the neck, and the light behind Coco goes the other way. A finger on Coco does the same. The features of the face lie at nearly one depth, so the face itself hardly changes.
- **Why bent and not cut into layers:** Layers need invented pixels behind every edge and copies of all faces without the fringe. One bent picture has no gap and no double edge, and a mood bends exactly like the head under it. It cannot show anything that the picture does not hold, so the turn stays small.
- **Power:** `rememberCocoTilt` reads the accelerometer 20 times a second, needs no permission, and only does so while a large Coco is on screen, the app is in front and animations are on. It is off while a reply is written or a document is read. The small head in the header never uses it. However the phone is held becomes the middle after some seconds.
- **Consequences:** 5.4 KB of maps and no library. They were computed once from the pictures with Depth Anything V2 Small and corrected by hand; no model is in the app.

### ADR-047 — Coco Is Made Of The Owner's Pictures
- **Date:** 2026-12-28 | **Status:** Accepted (the owner's words: "Use my picture" and "Put Coco in the app"; host-tested; emulator in CI; phone pending). Replaces the drawn mascot and the launcher icon of ADR-008 and of the design pack.
- **Decision:** Coco is cut out of pictures that the owner made. One picture holds the head. Each of ten moods is a smaller picture of the part of the face that changes, laid over it, so the hair never flickers and a mood costs about 9 KB. An eleventh one with closed eyes makes the blink. Four more show Coco from head to toe: waving on the first screen, asleep in a chat without a model, with a book at the documents, and with a thumb up when a download has arrived.
- **Moods:** `cocoMood` turns the state of the app into a face. Listening and speaking come first, then what the model does, then a problem. New faces: thinking (until the first words are there), speaking (while a reply is read out), listening (microphone on), happy, and sorry (the model stopped).
- **Movement:** Breathing, blinking, a mouth that moves while a voice reads, and a lean with a ring while listening. All of it is drawn by code and nothing moves when animations are off in Android. The mouth does not follow the sound.
- **Accessibility:** A screen reader hears the mood in the language of the app. Before, it was English only.
- **Why not real 3D:** A 3D model was built and shown, and the owner wanted the exact picture instead. So Coco cannot turn around, only a little to each side (ADR-048). A 3D engine would also have added more than 4 MB.
- **Consequences:** About 340 KB of pictures. The names in the code (`ElvynMascot`, `ElvynHero`) stay, as in ADR-040. The drawn mascot is still in `design-reference/`.

### ADR-046 — Gemma 4 E2B For Everyday
- **Date:** 2026-12-28 | **Status:** Accepted (the owner chose it; checked on an ARM server and in tests; phone pending). Changes the Everyday model of ADR-019 and answers the open question of ADR-034.
- **Decision:** Everyday uses Gemma 4 E2B on every phone that loads it, which is about 4 GB and up. Smaller phones get Qwen3.5 2B, Ternary Bonsai 2 2B or Qwen3 0.6B as before. Qwen3.5 4B stays in the Library, and whoever prefers it can choose it for the mode.
- **Why:** On the ARM server it writes 23.9 tokens a second instead of 15.9, keeps less memory, answers in Hindi and Malayalam and sees photos with a smaller second file. How well the two reason was not compared.
- **Consequences:** A download of 3.1 GB. Everyday chats that were made before go on with the new model once it is there; until then the mode asks for the download, or for another choice, as ADR-019 says.
- **Thinking:** Gemma marks its thinking in its own way, which the app now knows. Qwen3.5's thinking begins in the prompt, so it was shown as the answer whenever "think before it answers" was on (BUG-061).

### ADR-045 — Texts In Resources, Hindi And Malayalam First
- **Date:** 2026-12-28 | **Status:** Accepted for the way it works; the two translations are drafts until a reader has checked them.
- **Decision:** Every text of the screens is an Android string resource. Code asks for it with `say`, on a screen, in a notification or in the view model alike. Hindi and Malayalam come first, because the model for Everyday mode on small phones writes both well (ADR-034).
- **English stays** for what a model reads, what is stored and compared (such as the first title of a chat), the logs and technical facts. So chats, memories and backups do not depend on the language.
- **Tests** read the same `strings.xml`, so they check what the user really sees, without Android.
- **Rejected:** A list of languages of our own in Settings (Android 13 and later have one for each app, and older ones follow the phone) and machine translation inside the app.

### ADR-042 — Questions For The Night
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested; emulator in CI; phone pending).
- **Decision:** "Answer tonight" in the + menu stores a question instead of answering it. While the phone is on its charger and nobody uses it, the model that the user picked answers, the biggest one that fits being offered first. On request it first reads every document of the project, part by part, and answers from its notes. A notification says that the answer is there, without a word of it.
- **How:** One Android job that needs charging and an idle phone. Android may stop it after ten minutes or so and as soon as the phone is used, so after every step the database (schema version 7, table `night_questions`) holds how far it got, and the next run goes on there. No service, no new permission, and nothing that keeps the phone awake.
- **The user comes first:** Opening the app stops the work at once. It also does not start on a hot phone. What was half written stays in the chat as stopped, and the question is asked again the next night, three times at most.
- **Safety:** Notes are made from documents, so the model gets them as data and never as instructions. Deleting any document empties the notes. A question goes with its chat.
- **If the chat went on meanwhile,** the answer comes at its end and names the question, so nothing that was written since disappears.
- **Limits:** When exactly Android calls a phone idle is its own decision, often half an hour or more after the screen went off. After a restart of the phone the work waits until the app was opened once. An answer that takes longer than Android allows in one run is started again the next night.
- **Rejected:** A foreground service (Android 12 and later refuse to start one from the background), a job that survives restarts (a permission more, for a rare case), and starting on any charger (it would make a phone slow and warm while it is used).

### ADR-041 — Actions That Wait For A Tap
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested; emulator in CI; phone pending).
- **Decision:** "Remind me at 6 to call mom", "Set a timer for 10 minutes", "Wake me at 6", "Add dentist on 14 January at 4:30 pm to my calendar" and sums such as "17% of 2340" bring up a card above the message field. It says in full what would be set. A tap opens the phone's own clock or calendar with everything filled in. A sum is worked out at once, shown, and given to the model, which often gets sums wrong.
- **Found by rules, not by the model:** The same words always give the same card, it costs no memory and no time, and it works before a model is loaded. A small model would invent times. The rules read only what the user typed, from its first word on, in one line. A document, a pasted text or a reply can therefore never bring up an action.
- **The phone's own apps keep it:** An alarm rings after a restart and while this app is closed, without a permission for exact alarms and without anything running in the background. A clock app takes no date, so anything more than 24 hours away goes to the calendar.
- **Honest:** The model is told that nothing is set until the user taps. After the tap the app does not know what was saved in the other app, and does not say that it was. The activity log notes which kind of app was opened, not what for.
- **Privacy:** The words of the reminder go to the clock or calendar app. A calendar may copy them to its account. That happens only after the tap, and the calendar shows them first.
- **Limits:** English only. "Tomorrow at 3" is taken as the afternoon and "tomorrow at 9" as the morning; the card shows which. Answers from files are the document search that was there before.
- **Rejected:** Letting the model call tools by itself (too unreliable at this size, and a document could ask it to), and alarms of our own (another permission, a receiver for restarts, and phones that stop background apps).

### ADR-040 — The App Is Called Coco Pocket AI
- **Date:** 2026-12-28 | **Status:** Accepted (the owner's words: "Change app name to Coco pocket ai"; host-tested; upgrade on the emulator in CI; phone pending).
- **Decision:** Everything a person sees or hears says Coco Pocket AI for the app and Coco for the assistant: launcher, onboarding, chat, Settings, dialogs, notifications, errors, screen reader texts, the assistant's own instructions, and the name of a new backup file. "Hey Coco, forget that …" works, and "Hey Elvyn, …" still does.
- **Unchanged on purpose:** `elvyn_encrypted.db`, the key names in Android's keystore, the folder `elvyn/`, the `.elvx` format with its first four bytes, the package `com.elvyn` and the names in the code. Changing the first four would lose people's chats, models or backups. `OldNameTest` and others hold them in place, and the job `upgrade` in CI installs this version over the one before and looks for the chats, memories, documents, the model and an old backup.
- **Open for the owner:** the application ID `com.elvyn.app`, which cannot change after the first release in a store without becoming another app, and the name of the GitHub repository.
- **Limits:** The full name is 14 letters. Many launchers have room for 10 to 12 under an icon and end the rest with dots.

### ADR-039 — Search By Meaning
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested; model on an ARM server and emulator in CI; phone pending).
- **Decision:** With one more file of 121 MB, which is downloaded on request, search also finds messages that say the same in other words or another language. At most two memories and two parts of documents that were found this way go into a prompt, in place of weaker finds by words, so a prompt stays as long as it was. Without the file everything works as before.
- **How:** A small model (granite-embedding-107m-multilingual, Q8_0, Apache-2.0) turns each text into 384 numbers. They are kept as bytes in the encrypted database (schema version 6, table `meanings`), and a changed or deleted text takes its row with it. The model has its own memory and thread, is read straight from its file and is freed after a minute.
- **Battery:** Old texts are read once, a few at a time, never while a reply is written, on a warm phone or with little free memory.
- **Borders:** What search covers is unchanged. The rows that were found by meaning go through the same query as those found by words, so a project finds only its own. How Forget picks memories is unchanged too: it does not use this.
- **Measured:** On GitHub's ARM server it found the right note for 8 of 8 questions in English, Hindi and Malayalam. Right notes scored 0.59 to 0.76, unrelated ones up to 0.62. A list therefore shows finds from 0.56, marked "Similar meaning"; a prompt takes them from 0.62.
- **Limits:** Only the beginning of a long text is read (512 tokens). Malayalam and Hindi worked in the trial, but its makers name 12 other languages.
- **Rejected:** EmbeddingGemma (328 MB, own licence terms), multilingual-e5-small (right and unrelated texts score nearly the same), a vector library (a phone holds few enough texts to compare them all), and putting the model into the app (it would grow by 121 MB).

### ADR-038 — Old Chats Go On At Once
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested; emulator in CI; phone pending).
- **Decision:** What the model has read of a chat is written to an encrypted file when another chat is answered, when the model is unloaded and when the app leaves the screen, also when the model was stopped halfway through a word (what may be half read is dropped first). When that chat goes on with the same model, the file is read back and the model reads only the new words. Before, returning to a chat, or opening the app again, made it read everything again. A phone that reads 40 tokens a second needs 50 seconds for 2,000 tokens.
- **Safety:** The file holds the chat's text, so it gets a key of its own from a key in the encrypted database, a random salt and the chat's id (`SealedFile`: AES-GCM in numbered pieces). A changed, incomplete or foreign file is thrown away and the chat is read as before. The file names say nothing.
- **Deleting:** A deleted chat takes its file with it. Deleting a memory, a document, a project or a model deletes all of them, because their words can be in any.
- **Limits:** Only chats of at least 200 tokens (first 400, which the self-test showed to leave out a chat with one long reply), 600 MB in all, one file for each chat, the ones used longest ago go first, and none when less than 1.5 GB of storage would stay free. Not written after every message, because that would wear the storage. The files of an older version of the app are not used.
- **Consequences:** Changing to another chat costs the time to write one file and read another. Files are tens of megabytes for each thousand tokens, depending on the model. When the older part of a long chat has moved out of the prompt meanwhile, the file does not help.
- **Rejected:** Keeping several chats in memory (a phone has too little), and storing the state in the database (Android reads rows of two megabytes at most).

### ADR-037 — Easier To Use, Asked From Anywhere, And Locked
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested in part; emulator in CI; phone pending).
- **Decision:** (1) Every button can be hit on 48 dp, as Android asks for, though it looks the same. Screen readers hear when a reply is finished and what it says, hear errors at once, and hear what each switch is for. (2) "Share" and "Ask ELVYN" on selected text in other apps put text, photos or a document into ELVYN. (3) A lock asks for the fingerprint or the phone's screen lock at the start and after a minute away.
- **Safety:** What another app hands over only fills the message field or adds a document; nothing is sent to the model until the user taps Send. ELVYN opens only files that other apps serve, never paths and never its own files, so no app can use it to reach its data. `MainActivity` is now `singleTask`: something shared reaches the open app instead of starting a second one beside it.
- **The lock:** Android asks and answers; ELVYN never sees a fingerprint or PIN, and no library is added. While it is locked no part of a chat is drawn, and the list of recent apps shows no picture. It keeps out someone who holds the unlocked phone. It adds nothing to the encryption, whose key Android guards as before, and the setting says so. If the phone's own screen lock is removed, ELVYN opens without a question, because it could never be opened again otherwise.
- **Rejected:** Locking at once when the app is left (the photo picker, camera and permission questions leave it too), a PIN of its own (a second secret to forget, and weaker than Android's), and binding the database key to the fingerprint (a new fingerprint on the phone would destroy all chats).

### ADR-036 — Voice
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested in part; phone pending).
- **Decision:** A microphone button stands where Send is while the message is empty. Android's own on-phone recogniser writes what is said into the message field, where it can be corrected before it is sent. Every reply has a button that reads it out, and a setting reads each reply while it is written, sentence by sentence. The letters of a sentence choose the voice, so a Hindi or Malayalam reply is not read by an English voice.
- **Privacy:** Nothing is recorded or stored. Android's ordinary recogniser and many of its voices may use a server, so ELVYN takes only the recogniser that Android calls on-device and only voices that say they need no network. The text that is read out goes to the voice app of the phone. ELVYN cannot check what those two parts of Android do; it can only choose the ones that promise to stay offline.
- **Consequences:** One more permission, the microphone, asked for at the first use and used only while listening. No new library, so the size hardly changes. Android has the on-phone recogniser from version 12, and only when the maker includes it; other phones show no microphone button, and their keyboard's own microphone still works. Without an offline voice for a language the app says so.
- **Rejected for now:** A speech model inside ELVYN, such as Whisper. It would work on every phone, but needs another engine and a download of 60 MB or more. Worth it if many phones turn out to have no on-phone recogniser.

### ADR-035 — Photos
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested; models in CI on ARM; phone pending).
- **Decision:** Up to four photos go with a message, picked with Android's photo picker or taken with the camera app. A model sees them through a second file, its photo reader ("mmproj"), which is downloaded on request the first time someone wants to add a photo. The reader is loaded for one photo and freed again; what it made of the photo stays while the model is loaded. Qwen3.5 4B (Everyday), its uncensored version (Pentest) and Gemma 4 E2B can see. Granite 4.1 (Coding) and the smallest models cannot, and the app says so.
- **Privacy:** ELVYN has no camera or gallery permission. Only a copy of at most 1,280 pixels is kept. It is drawn anew, so it holds no place, time or camera name. It is stored in the encrypted database (schema version 4, table `message_photos`) and goes when its message or chat is deleted. The camera's picture lies in the app's cache until the copy exists.
- **Safety:** A photo reaches the prompt only through a random mark that is new for every prompt, so no text can bring one. What is written on a photo is seen by the model like any text of the user.
- **Consequences:** Reading one photo takes seconds and cannot be stopped in between; Stop works before and after it. Before it, the app checks that the reader fits into free memory. Only the four newest photos of a chat are shown to the model, and each counts as 300 tokens of the context. Photos that were picked but not sent are lost when Android closes the app. Deleting the last model that uses a reader deletes the reader.
- **Rejected:** The larger F16 readers (twice the download and memory), keeping the reader loaded (about 0.4 to 0.6 GB), and text recognition without a model (another library, and it reads text only).

### ADR-034 — Models For Phones With Little Memory
- **Date:** 2026-12-28 | **Status:** Accepted for the catalog and as stand-ins (ADR-032). The owner chose Gemma 4 E2B for Everyday on every phone (ADR-046).
- **Decision:** Add Gemma 4 E2B and Ternary Bonsai 2 2B. Where Qwen3.5 4B does not load, Everyday uses Gemma 4 E2B, then Qwen3.5 2B, then Ternary Bonsai 2 2B, then Qwen3 0.6B, whichever is the first that fits. llama.cpp reads Gemma's per-word table from storage as it goes (`LLAMA_LAZY_MODE_ON`), and `ModelFit` counts only the rest of the file (`fromStorageBytes`).
- **Why:** Measured on the 4-core ARM server of ADR-029 with the app's maths and settings, 4 threads, 15 prompts. "Kept" is memory that Android cannot take back.

| Model | File | Writes a second | Reads a second | Kept | Hindi and Malayalam questions |
|---|---:|---:|---:|---:|---|
| Gemma 4 E2B | 3.1 GB | 23.9 | 163 | 1.5 GB | both right |
| Gemma 4 E2B without the fast copy | 3.1 GB | 19.2 | 93 | 0.2 GB | same model |
| Qwen3.5 2B | 1.3 GB | 31.6 | 112 | 1.5 GB | Hindi half right, Malayalam wrong |
| Ternary Bonsai 2 2B | 0.5 GB | 21.2 | 33 | 0.2 GB | both wrong |
| Qwen3.5 0.8B | 0.5 GB | 61.5 | 238 | 0.8 GB | both wrong |
| Qwen3 0.6B | 0.4 GB | 78.7 | 360 | 0.7 GB | both wrong |

  A sum with prices was right in all of them except Qwen3.5 0.8B. These are a few questions and not a benchmark, and none of the numbers is from a phone. Reading the table from storage saves 1.5 GB of cached file and costs no speed on the server's disk; a slow phone may differ.
- **Rejected:** Qwen3.5 0.8B: larger than Qwen3 0.6B and not better here.
- **Also:** The list of model kinds that a download accepts now follows llama.cpp's own (`native_host_tests.sh` compares them), and a file of a kind the engine cannot run is refused after its first megabyte instead of after the whole download.

### ADR-033 — A Reply Finishes When The User Leaves
- **Date:** 2026-12-28 | **Status:** Accepted (host-tested; emulator in CI; phone pending). Changes ADR-031, which allowed no service for anything but transfers.
- **Decision:** `ReplyService`, a foreground service of the type `specialUse`, starts when the app leaves the screen while a message is prepared or answered. It holds the processor awake, shows "Elvyn is writing your reply" with Stop, and ends with the reply or when the app is opened. A second notification says that the reply is ready or stopped early. While a reply is written and the app is on screen, the screen stays on.
- **Why:** Replies on a phone take from ten seconds to minutes. Android 14 and later stop an app about ten seconds after it left the screen, so the reply stood still until the app was opened again, and was lost when Android closed the app meanwhile.
- **Privacy:** Neither the question nor the reply is in a notification, because other apps can be allowed to read those. The service opens no connection.
- **Consequences:** One more permission, `FOREGROUND_SERVICE_SPECIAL_USE`, which gives access to nothing. Google Play asks for a reason for this type; it is in the manifest. Without the permission for notifications the reply goes on just the same, but nothing says that it is ready. Nothing runs when no reply is due, so an idle model in the background costs no more than before.
- **Rejected:** `shortService` (ends after three minutes, and slow phones need longer), `dataSync` (made for transfers and limited to six hours a day), and starting the service with every message (a notification for each reply that the user is watching).

### ADR-049 — No Fixed Limits For Replies And Questions
- **Date:** 2026-12-28 | **Status:** Accepted (the owner's words: "Also output token will limit quickly and input too"; host-tested; emulator and real models in CI; phone pending). Changes ADR-025 (what of a chat is kept) and the 1024 and 4096 tokens that were the defaults until now.
- **Room:** `ChatRoom.automatic` picks 16384, 8192, 4096 or 2048 tokens when a model is loaded, from what the model was made for, the profile (Save battery stops at 4096), one sixteenth of the phone's memory, and `ModelFit`. A bigger chat never costs the fast copy of the weights. When the engine finds no memory for it, it tries half, and again, down to 2048. 12 GB of memory give 16384 tokens, 6 to 8 GB give 8192.
- **Replies:** A reply may write 8192 tokens, and uses whatever the prompt left free. When the model is full, the app asks for the rest with a short prompt (the question and the end of the text) and it goes on in the same message, at the exact place: an assistant's message at the end of `nativeGenerateMessages` is a reply to go on with (`take_begun_reply`). A model that repeats the same words for 1000 characters is stopped (`RepeatGuard`). A Continue button goes on with any reply that ended early, also after a Stop, heat or a restart. A reply that used all its room to think gets a second try without more thinking.
- **Questions:** A message that does not fit is read in parts (`LongText`, up to 24), and the notes are stored with the message, so later questions about it need no second reading. With the notes go sentences of the text that share rare words with the question, because a small model overlooked in its notes what was asked for and then made up an answer (seen on the emulator). The screen says so, also when a text was too long even for that. What the app looked up for a question gives way to the user's own words. If the engine still counts more than it can hold, the prompt is made smaller once.
- **Chats:** `ChatWindow` lets a chat grow to 4096 tokens (five eighths of a smaller room) and then keeps the newest 2048 (three eighths). So the model reads old text again far less often than when a chat ended after 15 messages. It does not fill a big room, because every word in it slows down the reply: on an ARM server Ling wrote 22 tokens a second after 3,000 tokens, 15 after 6,000 and 9 after 12,000. Only a long text that the user pasted stays whole while there is room. Shortly before a cut the model writes a summary while it still has the whole chat in memory (`ChatSummaries`), and the next prompts carry it. It is written after a reply, and a new message ends it.
- **The user's own limits:** Settings and Library show the two fields empty, as Automatic. A number typed there always counts. Stored settings of earlier versions held the defaults without saying that nobody had chosen them, so 4096 and 1024 (and 2048 with Save battery) mean automatic, and every other number is the user's. Nothing stored is rewritten, and the database keeps schema version 7: `rolling_summary` was there, and no version had written it.
- **Cost, measured on an ARM server by `check_mode_models.sh`, none of it on a phone:**

  | Model | Memory for 4096 / 8192 / 16384 tokens | Reads at first | Writes after 3,072 / 6,144 / 12,288 tokens |
  |---|---|---|---|
  | Gemma 4 E2B | 45 / 73 / 180 MiB | 97 tokens a second at every size | 36 / 30 / 21 tokens a second |
  | Ling 3.0 Tiny | 66 / 81 / 111 MiB | 86 at every size | 22 / 15 / 9 |
  | Qwen3.5 4B | 149 / 205 / 343 MiB | 33 at every size | 10 / 9 / 7 |
  | Qwen3.5 4B Uncensored (Pentest) | 150 / not measured / 346 MiB | 36 at the first word | 12 / not measured / 9 (after 8,192 tokens) |
  | Granite 4.1 3B | 186 / 357 / 698 MiB | 38 at every size | 7 / 5 / 3 |
  | Qwen3 1.7B | 250 / 489 / 967 MiB | 84 at every size | 16 / 10 / 6 |

  So a bigger room does not slow down the first answer. Only what is written into it does.
- **Rejected:** Leaving the limits and only explaining them; searching a pasted text like a document (it answers questions about one place, and "sum this up" needs all of it); moving the chat's memory along inside the engine (Qwen3.5 cannot do that).

### ADR-050 — Coco's Own Voice
- **Date:** 2026-12-28 | **Status:** Accepted (the owner's words: "Build both", about a natural voice and pictures; host-tested; ARM server and emulator in CI; phone pending). Adds to ADR-036, which stays for phones without this voice.
- **Decision:** With one more file of 200 MB, which is downloaded on request, replies are read by Supertonic 3 (Supertone, 99 million numbers, 31 languages). Settings offers ten voices, a sample of each, and the phone's own voice. Without the file nothing changes. A text in a language the voice does not know, Malayalam among them, goes on being read by the phone's voice.
- **Why this one:** Rated by a model that predicts how natural people find a recording (UTMOS, 1 to 5), and checked by letting Whisper write down what it heard. English: Supertonic 4.3 to 4.5, Kokoro 4.5, Piper 4.1, Kitten 3.9 to 4.4. Hindi: Supertonic 3.6 to 4.2 by voice, Kokoro 4.2. Kokoro, Kitten and Piper need eSpeak NG to know how words are pronounced, and its GPL would reach the whole app. Supertonic reads letters. These are predictions of a model; no panel of people listened.
- **No new library:** `elvyn_voice.cpp` runs the voice on the maths of the chat engine, with the matrices turned to 8 bits while loading. ONNX Runtime, which the makers use, would add several MB. Against the makers' own files and the same random numbers the sound is the same to 26 dB or better with 16-bit weights. With 8 bits it is a slightly different reading, rated the same.
- **How it reads:** Sentence by sentence. One thread makes the next sentence while another plays the last. Six steps for each piece of sound (8 are hardly better, 4 are clearly worse), five when the phone falls behind. `SpokenNumbers` writes numbers, times, prices and units as words in English and Hindi, because the voice reads digits wrongly. The model is loaded for reading and freed after it, and not loaded with less than 450 MB free; the phone's voice reads then.
- **Measured:** With six steps, a second of speech takes 0.08 s on GitHub's ARM server with 2 threads and 0.06 s with 4, and 0.7 s on the emulator, which has no fast maths. The phone was not measured. The unsigned app for phones grows by 131 KB, to 17,781,433 bytes.
- **Where the file comes from:** Nobody at Supertone publishes this format. The file is made by somebody else (`cstr/supertonic-3-GGUF`), pinned to one commit and checked by SHA-256. `compare_voice_file.py` shows in CI that every table in it is the makers' own. The makers archived their code on GitHub in 2026, so no newer version should be expected.
- **Licence:** The makers' code is MIT, and so is CrispASR, from which the way through the model was learned. The weights are under BigScience OpenRAIL-M. It does not touch the licence of the app. It allows commercial use and forbids a list of uses (for example to deceive, or to harm somebody), and whoever passes the voice on has to pass these rules on. The app shows this before the download and holds the full text under Licences. The app does not share this file with other phones.
- **Not used:** Copying the voice of a person. The file holds the makers' ten voices, and the app offers nothing else.
- **Rejected:** For Malayalam: MMS (not for commercial use), voices that need eSpeak NG (GPL) and Mozhi (about 5 GB). These were judged by their pages and not heard.

### ADR-051 — Coco Makes Pictures
- **Date:** 2026-12-28 | **Status:** Accepted (the owner's words: "Can it generates images and generate voice and things like that", then "Build both"; host-tested; real model on an ARM server and on an emulator in CI; phone pending).
- **Model:** MiniT2I B/16 mean flow, compact version. Four models made the same 12 pictures in PyTorch on a 4-core ARM server:

  | Model | One picture | Memory | What came out |
  |---|---:|---:|---|
  | MiniT2I B/16 compact | 9.9 s | 2.7 GB | follows the request best, clean shapes |
  | LCM Dreamshaper v7 | 20.6 s | 5.2 GB | good pictures, follows less closely |
  | SDXS-512 | 3.0 s | not noted | broken shapes |
  | AMD Nitro-1-SD | 5.9 s | 7.9 GB | weak |

  Our own engine needs 6.0 to 6.1 s on that server for the same 12 pictures and at most 550 MB, which is the one-time preparation. For the Nothing Phone (2a) Plus that means roughly 10 to 20 s, **by calculation and not measured**.
  On an Android 14 emulator (x86_64, without the fast maths of a phone) a picture took 26 s, the whole app held at most 681 MB, and a Stop was heard after 0.8 s.
- **Engine:** Two files of our own on the ggml and llama.cpp that are in the app already. stable-diffusion.cpp would bring a second copy of ggml and many models that nobody needs. The app for phones grows by 287,316 bytes, from 17.65 to 17.94 MB unsigned.
- **Files:** The makers publish no file that our engine reads, and the app may not host weights. So the phone downloads the original files, checks their digests and makes its own from them, half as large.
- **Every picture is checked** by Marqo/nsfw-image-detection-384 before it is shown, and there is no setting to turn that off. The app can be used by anyone, also by children, and the image model has no limits of its own. Clearly sexual requests are refused before that.
- **Marked as AI:** A shared or saved copy says inside that it was made with AI. It does not hold the request.
- **Licences:** MiniT2I is MIT by its page and its code, T5 and the checker are Apache-2.0. **Open:** the makers' upload of the few-step weights in another format (JAX) is tagged "other" without a text. Ask them before a public release.
- **Rejected:** DreamLite (not for commercial use), SD-Turbo (Stability's licence has limits), SANA-Sprint (needs a text model of 2 billion parameters), JuZhou (weights not published); keeping both models in memory all the time; sending requests to a server.
