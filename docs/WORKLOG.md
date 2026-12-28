# ELVYN Worklog

## 2026-12-26 — Initial Host Build (Phase 1–8)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Recon | `find <home> ...` (unsandboxed) | 0 | Verified `AGY_START_HERE.md`, both PDFs absent; `elvyn-design-reference-pack (1).zip` later extracted at 11:30. |
| Native Pin | `git clone --depth 1 --branch v1.2.0 llama.cpp` | 0 | Pinned `7b923e60af99239b876f33c192b736623ab573cf` to gitignored `third_party/llama.cpp`. |
| Baseline Build | `./gradlew test :app:assembleDebug :app:lintDebug` | 0 | 17/17 JVM tests pass; unoptimized debug APK `91.77 MB` compressed (`88 MiB`). |

## 2026-12-26 — Optimization & Design Pack Integration (Interrupted Session)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Design Pack | Extracted `elvyn-design-reference-pack (1).zip` | 0 | Ported `Tokens.kt`, `Theme.kt`, `Glyph.kt`, `MascotPath.kt`, `Halftone.kt`, `ElvynMascot.kt`, `ElvynHero.kt`, AI `ElvynPersona`, adaptive launcher icon; removed `material-icons-extended` & `org/bouncycastle/pqc/**`. |
| Hardening | Code edits + expanded tests | 0 | Added `upsertById`, `AgentTaskRunner`, 30 Hz UI streaming coalescing, cached Markdown renderer, R8 release rules; expanded to 26/26 JVM tests (`Recall@3=1.0`, `0` cross-project leaks); debug APK reduced to `55.75 MB` compressed. |

## 2026-12-26 — Recovery, Crash Fix & Final Verification (Current Session)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| State Recovery | `git status`, `ps aux`, `adb devices -l`, `lsusb` | 0 | No live Gradle daemons; no Android device connected (`VirtualBox USB Tablet` only); design pack verified in `design-reference/elvyn-design-reference-pack/`. |
| Toolchain Diag | `ls -la /usr/lib/jvm/` & sandbox Gradle probe | 1 | Diagnosed JDK 25 JRE lacking `javac` vs JDK 21 (`/usr/lib/jvm/java-21-openjdk-amd64`), plus read-only `~/.gradle` and `~/.android` inside sandbox. |
| AndroidTest Compile | `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ... gradle :core:database:compileDebugAndroidTestKotlin --rerun-tasks --no-daemon --offline` | 0 | `BUILD SUCCESSFUL in 49s` (24/24 tasks executed); surfaced 2 `arrayOf<Any>` warnings in `ElvynDatabaseHelper.kt`. |
| Crash Diagnosis | `javap` on `sqlcipher-android-4.22.0-runtime.jar`, `strings` on `libsqlcipher.so`, Python `sqlite3` test | 0 | **Confirmed fatal launch crash:** `db.execSQL("PRAGMA secure_delete = ON;")` throws `SQLiteException` because `PRAGMA secure_delete = ON;` returns `SQLITE_ROW` while `execSQL()` calls `nativeExecuteForChangedRowCount()`. Also confirmed `key.fill(0)` wipes SQLCipher's retained `password` array and `enableWriteAheadLogging()` in `onConfigure` resets `foreign_keys` to `0`. |
| Fixes Applied | Edits to `ElvynDatabaseHelper.kt`, `ElvynDatabaseRepository.kt`, `SqlCipherInstrumentedTest.kt`, `KeystoreKeyManager.kt`, `elvyn_llama.cpp`, `ElvynHero.kt`, `Halftone.kt`, `ChatScreen.kt`, `proguard-rules.pro` | 0 | Fixed DB `onConfigure` (`setWriteAheadLoggingEnabled(true)`, `setForeignKeyConstraintsEnabled(true)`, `rawQuery("PRAGMA secure_delete = ON;")`), kept `dbKey` alive until `close()`, used `upsertById` in `insertMessage()`, `.commit()` in `KeystoreKeyManager`, UTF-16 JNI input `jstring_to_utf8_safe` + output `utf8_to_jstring_safe`, Canvas zero-radius guards, scroll clamp, R8 `AndroidViewModel` keep rule. |
| Full Build Suite | `gradle test :core:database:assembleDebugAndroidTest :app:assembleDebugAndroidTest :app:assembleDebug :app:assembleRelease :app:lintDebug --no-daemon --offline` | 0 | `BUILD SUCCESSFUL in 6m 52s` (632 tasks: 176 executed). Built debug, release-unsigned, and both androidTest APKs cleanly. |
| Fresh Tests & Release Lint | `gradle test --rerun-tasks :app:lintRelease --no-daemon --offline` | 0 | `BUILD SUCCESSFUL in 3m 22s` (345/345 tasks executed). **26/26** JVM tests pass (`1.143s`, `Recall@3=1.0`, `0` cross-project leaks). `:app:lintRelease`: **0 errors, 9 warnings**; `:app:lintDebug`: **0 errors, 28 warnings**. |
| All AndroidTest Compile | `gradle :app:compileDebugAndroidTestKotlin :core:*:compileDebugAndroidTestKotlin --no-daemon --offline` | 0 | `BUILD SUCCESSFUL in 31s` across all 7 Android modules. |
| APK / ELF / JNI / R8 Audit | Python `zipfile` + `sha256sum` + `zipalign -c -P 16 -v 4` + `llvm-readelf -l` + `llvm-nm -D` + `seeds.txt`/`mapping.txt` + `grep` | 0 | Debug `55.75 MB` (`e70b6722...`), Release `18.97 MB` (`269598ee...`); 0 disallowed assets; 0 BouncyCastle PQC entries; all 4 `arm64-v8a/*.so` `LOAD` `0x4000` + `zipalign -P 16` OK; all 11 JNI exports present; `MainViewModel(Application)` & JNI/SQLCipher/PDFBox R8 seeds verified; `openConnection()` confined strictly to `OfflineNetworkGate.kt:37,90`. |

## 2026-12-26 — LDPlayer Installation, Crash Fix, Native `x86_64`, & UX Reconstruction

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| LDPlayer Probe | `adb -s <emulator-ip>:5555 shell getprop ...` | 0 | Android 14 (API 34), `V2329A`, primary ABI `x86_64` (`abilist=x86_64,arm64-v8a,...`, `libhoudini.so`), 8 cores (SSE4.2, no AVX/AVX2/FMA), `8150700 kB` RAM, `25G` `/data`. |
| Baseline Repro | Download `Qwen3.5-2B` + scroll `LibraryScreen`, run `am instrument` | 1 | Confirmed live post-download crash (`IllegalArgumentException: Key "qwen35-2b-q4km" was already used`, `ApplicationExitInfo` reason `4`), confirmed `libhoudini` stalled inference (`84% sys`), and confirmed `SqlCipherInstrumentedTest` crashed (`ClassNotFoundException: AndroidJUnitRunner`). |
| Native + Engine Fixes | Edits to `CMakeLists.txt`, `core/inference/build.gradle.kts`, `app/build.gradle.kts`, `elvyn_llama.cpp`, `LlamaCppEngine.kt` | 0 | Added `x86_64` build (`GGML_SSE42=ON`, AVX/FMA/KleidiAI `OFF`) alongside `arm64-v8a` + local `.cxx` KleidiAI reuse; added C++ `try/catch` + RAII guards + Jinja-first chat formatting + BOS dedup + `enableThinking`. |
| Catalog, Models & DB | Edits to `DomainModels.kt`, `ModelCatalog.kt`, `ModelStorageManager.kt`, `GgufMetadataParser.kt`, `ElvynDatabaseRepository.kt`, `core/database/build.gradle.kts`, `gradle/libs.versions.toml` | 0 | Fixed premature verification label (`VERIFIED_HASH`), throttled transfer progress, added custom HTTPS GGUF download + `GgufReader` buffer reuse, added 11 categorized HF models, wired `AgentTaskRunner` steps/tasks, added `androidx-test-runner 1.7.0`. |
| UI/UX Reconstruction | Added `OnboardingScreen.kt`; updated `MainActivity.kt`, `ChatScreen.kt`, `LibraryAndAgentScreens.kt`, `SettingsScreen.kt`, `ProjectsAndMemoryScreens.kt`, `MainViewModel.kt`, `ElvynContainer.kt`, `Theme.kt`, `MarkdownRenderer.kt`, `SkillsAndContext.kt` | 0 | Added onboarding flow; removed `ElvynHero` hero card from Chat in favor of compact `28 dp` header mascot + interactive model/project chips + editorial messages + clean sans composer + modal sheets + `ModelConfigSheet`; fixed duplicate `LazyColumn` keys; separated `Settings` from `Diagnostics`; added `AgentTaskRunner` monitor; updated `MarkdownParserTest` & `ModelCatalogTest`. |
| Final Host Verification | `gradle :app:assembleDebug test :app:lintDebug`, `gradle test --rerun-tasks`, `zipalign -c -P 16 -v 4`, `sha256sum` | 0 | **29/29** JVM unit tests PASS; `:app:lintDebug` **0 errors, 28 warnings**; dual-ABI `app-debug.apk` `69,758,262 B` (`8999f5e4...`) `zipalign -P 16` PASS; `database-debug-androidTest.apk` `16,545,405 B` (`84b214e1...`). |
| Live LDPlayer E2E Verification | `am instrument`, Hugging Face downloads, loads, multi-turn chats, switches, project isolation, agent task, restart | 0 | `SqlCipherInstrumentedTest` **2/2 PASS (1.165s)**; downloaded & SHA-256 verified `Qwen3-0.6B` & `Dolphin-3.0-Llama3.2-1B`; loaded natively (`x86_64`) in `1.3–1.6s`, generated responses across model switches, completed `"Offline workspace check"` (`4/4` steps), survived `am force-stop` cold restart cleanly with `0` crashes in `ApplicationExitInfo`. |

## 2026-12-27 — Principal Architecture, Lifecycle, Performance, UX, Storage & Reset Program

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Baseline & Audit | `git status -sb`, `adb devices -l`, SHA-256 snapshot (86 files) | 0 | No commits yet; all files preserved. `adb devices -l` empty (no emulator or phone connected). Audited all core, app, native, manifest, and backup files; identified `BUG-024`..`BUG-029`. |
| Lifecycle & Inference | Edited `DomainModels.kt`, `SkillsAndContext.kt`, `elvyn_llama.cpp`, `InferenceContract.kt`, `LlamaCppEngine.kt`; added `GenerationSessionController.kt` | 0 | Full residency state machine (`READY_RESIDENT` <-> `BACKGROUND_RESIDENT`, `EVICTED_BY_SYSTEM`, `RESTORING`, `UNLOADING`), telemetry-only `onTrimMemory`, process-scoped streaming with DB checkpoints + `peekLiveText()`, prefix KV-cache reuse, multi-turn `nativeGenerateMessages`, `PerformanceProfile` (`Q8_0` KV w/ `F16` fallback), reusable `utf16_scratch`, sysfs CPU topology. |
| Startup, UX & Streaming | Edited `ElvynApplication.kt`, `ElvynContainer.kt`, `MainActivity.kt`, `MainViewModel.kt`, `ChatScreen.kt`, `LibraryAndAgentScreens.kt`, `SettingsScreen.kt`, `MarkdownRenderer.kt`; added `SyntaxHighlighter.kt` | 0 | Async container init + lazy `LlamaNativeBridge`; eliminated onboarding flash; `withFrameNanos` dirty-flag streaming drain; incremental Markdown + math/HR/links + off-main-thread syntax highlighting; persistent composer draft; rename/archive/unarchive conversations; `Unload & Exit`. |
| Storage, Privacy & Reset | Added `ElvynStorageLayout.kt`, `ElvynFactoryResetManager.kt`; edited `ModelStorageManager.kt`, `KeystoreKeyManager.kt`, `ElvynDatabaseHelper.kt`, `ElvynDatabaseRepository.kt`, `backup_rules.xml`, `data_extraction_rules.xml` | 0 | Structured `filesDir/elvyn/` layout + legacy migration + HTTP 416 / `Content-Range` fixes + `root`/`external` backup exclusions + sync `.commit()` key destruction + full Factory Reset with typed `RESET` confirmation and residual scan. |
| Tests & Full Build | `gradle test --rerun-tasks :app:assembleDebug :app:assembleRelease :app:lintDebug :app:lintRelease --no-daemon --offline` (task-162/171/187) | 0 (except offline `runner:1.7.0` for `lintDebug`) | **40/40** JVM unit tests PASS (`fail=0 err=0 skip=0`); `:app:assembleDebug` (`71,413,154 B`, `028d2418...`) + unsigned `:app:assembleRelease` (`32,946,607 B`, `3c54e192...`) PASS; `:app:lintRelease` **0 errors, 9 warnings**. `:core:database:assembleDebugAndroidTest` & `:app:lintDebug` offline blocked by uncached `androidx.test:runner:1.7.0`. |
| Binary / ELF / Security Audit | `zipalign -c -P 16 -v 4`, `llvm-readelf -l`, `llvm-nm -D`, R8 `seeds.txt`, APK zip scan, grep boundary check | 0 | All 8 `.so` libs `LOAD` `0x4000`, 15/15 JNI symbols on both ABIs, 0 PQC / 0 disallowed assets, `openConnection()` strictly in `OfflineNetworkGate.kt:37,90`, zero `System.exit`/`killProcess`/`security-crypto`/`onTaskRemoved`. |

## 2026-12-27 — Physical Device Validation & Release Readiness Gate

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Device & Emulator Probe | `adb devices -l`, `ip neigh`, SDK emulator dir check | 0 | No ADB device attached; `<emulator-ip>` (LDPlayer) `FAILED` in ARP; no local AVD/emulator installed. |
| Release Audit & Bug Repro | `aapt2 dump permissions`, merged manifest dump, SARIF inspection, host Python SQLite V1→V2 repro | 0 | **Reproduced `BUG-030`** (V1→V2 `messages_fts` rowid collision `IntegrityError` after deleted row), discovered **`BUG-031`** (unused `work-runtime-ktx` injecting `WAKE_LOCK`/`RECEIVE_BOOT_COMPLETED`/`FOREGROUND_SERVICE` + boot receivers), and identified **`BUG-032`..`BUG-035`** (PID reuse, multi-activity stop race, duplicate streaming placeholder, reset cancel race). |
| Fixes Applied | Edited `ElvynSchema.kt`, `ElvynDatabaseHelper.kt`, `app/build.gradle.kts`, `DomainModels.kt`, `LlamaCppEngine.kt`, `ElvynApplication.kt`, `ElvynContainer.kt`, `GenerationSessionController.kt`, `ElvynFactoryResetManager.kt`, `MainViewModel.kt`, `ChatScreen.kt`, `SchemaContractTest.kt`, `SqlCipherInstrumentedTest.kt`, `InferenceCoreTest.kt`, `StorageLayoutTest.kt`; added `ic_launcher_monochrome.xml`, `scripts/benchmark_device.sh`; moved `mipmap-anydpi-v26/` -> `mipmap-anydpi/` | 0 | All 6 defects fixed + `ObsoleteSdkInt` & `MonochromeLauncherIcon` genuinely resolved. |
| Host Build / Test / Release Lint | `gradle test --rerun-tasks :app:assembleDebug :app:assembleRelease :app:lintRelease --no-daemon --offline` (task-253) | 0 | `470/470` tasks executed, **42/42 JVM tests PASS**, `app-debug.apk` `69,036,450 B` (`38089bae...`), `app-release-unsigned.apk` `32,798,078 B` (`b69d7089...`, 217 entries), `:app:lintRelease` **0 errors / 6 warnings**. |
| AndroidTest Build & Debug Lint | `gradle :core:database:assembleDebugAndroidTest --no-daemon` (task-258) + `gradle :app:lintDebug --no-daemon` (task-263) | 0 | Resolved `androidx.test:runner:1.7.0` legitimately; `database-debug-androidTest.apk` `16,610,941 B` (`9ac767c7...`, 3 tests) PASS; `:app:lintDebug` **0 errors / 25 warnings** (down from 28). |
| Final Audit | `aapt2 dump permissions`, `zipalign -P 16`, `llvm-readelf`, `llvm-nm`, R8 `seeds.txt` (709 lines), host SQLite migration + rollback proof | 0 | Zero WorkManager/boot/FGS components/permissions; all 8 `.so` `LOAD 0x4000`; 15/15 JNI exports on both ABIs; 0 PQC / 0 disallowed; `openConnection()` confined to `OfflineNetworkGate.kt:37,90`. |

## 2026-12-27 — Full Audit and GitHub Migration

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Backup | Archive of the working tree outside the repository | 0 | Extracted and all 196 file hashes matched. |
| Baseline | `./gradlew test --rerun-tasks` on unmodified source | 0 | All existing tests passed. |
| Audit | Every candidate file read | - | 35 findings in `CODE_AUDIT_MATRIX.md`. |
| Reproduction | New tests on unmodified source | 1 | Confirmed the streaming deadlock, GGUF stack overflow and "Forget" defect. |
| Fixes | `LlamaCppEngine.kt`, `GgufMetadataParser.kt`, `KeystoreKeyManager.kt`, `SettingsScreen.kt`, `gradle-wrapper.properties` | - | BUG-036 to BUG-039; wrapper checksum. |
| Full gate | `./gradlew test :app:assembleDebug :app:assembleRelease :core:database:assembleDebugAndroidTest :app:lintDebug :app:lintRelease --continue` | 0 | 5m 34s; 45/45 tests; lint 0 errors / 25 warnings per variant. |
| Secret scan | gitleaks 8.30.1 | 0 | No leaks. LAN address and home paths in older notes were replaced by placeholders. |
| Device | `adb devices -l` | 0 | None attached. No device tests run. |
| Publish | `git push` to `craycrosair/elvyn-android` | 0 | Initial commit `655f02f`. Created private, then made public at the owner's request. |
| Fresh clone | Same full gate in a new clone | 0 | 10m 52s; 45/45 tests; APKs and lint pass. An earlier attempt failed because it filled the RAM-backed `/tmp`. APK hashes differ from the main checkout, so builds are not reproducible across paths. |
| CI | GitHub Actions run 52105740177 | 0 | Both jobs passed. |

## 2026-12-27 — AUD-003 Control-Token Injection

No Android SDK was available in this environment, so app builds and unit tests ran in GitHub Actions. The native host test ran locally and in CI.

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Baseline | CI on `0c9f9a0` | 0 | Unit tests step passed; the source holds 45 tests, none ignored. |
| Reproduction | `elvyn_prompt_test` on the original prompt code | 1 | 44 injection checks failed: hostile text added control tokens on every template and fallback. |
| Reproduction | CI run 52110828614 on `abd4c77` | 1 | `fencedDataCannotCloseItsOwnBlock` failed as expected. |
| Fix | `elvyn_prompt.cpp`, `TextSafety.kt` | - | Prompt parts tokenised separately; fence escaping widened (BUG-041, ADR-017). |
| Native host test | `./scripts/native_host_tests.sh` | 0 | 123 checks passed. |
| Full gate | CI run 52111037638 on `01541db` | 0 | 46/46 unit tests, native host test, three APKs and lint. |
| Device | `adb` not available | - | No device tests run. |

## 2026-12-27 — AUD-002 Forget Requests

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Design | Traced the request from chat to storage, search and prompts; owner approved ADR-018 | - | One "Remember …" can be stored twice; polite Forget requests were saved without review. |
| Reproduction | `ForgetDefectTest` on unmodified source | 1 | 4 of 5 failed. The fifth guards "Don't forget …" and passed. |
| Fix | `ForgetMatcher.kt`, `MemoryEngine.kt`, `Tier0DeterministicExtractor.kt`, `ElvynDatabaseRepository.kt`, `MainViewModel.kt`, `ProjectsAndMemoryScreens.kt`, `SkillsAndContext.kt` | - | See ADR-018. |
| Host tests | JVM build of `:core:common`, `:core:memory` and `:core:agent` sources with their tests | 0 | 28/28, including 17 new. The Android modules cannot be built in that environment, so they are left to CI. |
| Schema check | Repository schema in host SQLite 3.45.1 | 0 | Deleting a memory removed its sources, revisions, relations, decision and search row. |
| Merge of `main` | Work modes and faster reply start brought in; both behaviours kept | - | Loading a mode's model hid the Forget result, so it is shown again after the load. |
| Prompt paths | `ForgetPromptTest`; `./scripts/native_host_tests.sh` with a memory removed from the beginning | 0 | A deleted memory leaves the pinned block, the newest message and the prompt cache, on a plain and a Qwen3.5-type model. Host tests 33/33. |
| Device | - | - | None attached. The card, the SQLCipher delete test and regenerate have not been run. |

## 2026-12-27 — Work Modes

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Research | Model cards, licences and pinned llama.cpp support | - | One model picked per mode; owner approved all three (RESEARCH_LOG R-20261227-01). |
| Change | `WorkModes.kt`, catalog, `MainViewModel.kt`, Chat and Library screens | - | Mode per chat, own model and instructions, download offer (ADR-019). |
| Static checks | `./scripts/static_checks.sh` | 0 | All four checks ok. |
| Full gate | CI run 52117442710 on `037d05c` | 0 | Unit tests (54 in the source), native host test, three APKs and lint. |
| Real models | Mode models run 52117442781 on `037d05c` | 0 | Three downloads match size and SHA-256, load and answer one question without thinking. |
| Device | `adb` not available | - | No device tests run. The new screens have no automated UI test. |

## 2026-12-27 — Faster Reply Start

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Reproduction | `elvyn_prompt_cache_test` with snapshots switched off | 1 | The Qwen3.5-type model read all 416 tokens of the chat again (BUG-042). |
| Fix | `elvyn_prompt_cache.cpp`, `SkillsAndContext.kt` | - | Snapshots of the recurrent state; stable beginning of the prompt (ADR-020). |
| Native host tests | `./scripts/native_host_tests.sh` | 0 | Both tests pass; at most 66 of up to 416 tokens read per message. |
| Real models | Mode models run 52118699895 on `3b142f6` | 0 | Second question: 44 of 107 tokens read on both Qwen3.5-4B files, 16 of 105 on Granite. Snapshots: 105 MB for Qwen, none for Granite. |
| Full gate | CI run 52118699901 on `3b142f6` | 0 | Unit tests (56 in the source), native host tests, three APKs and lint. |
| Device | `adb` not available | - | No device tests run. |

## 2026-12-27 — Reply Engine Fixes (AUD-007, 008, 009, 021, 031)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Measurement | Token counts with the Qwen2, Qwen3.5, Llama 3 and Refact vocabularies in the pinned llama.cpp | 0 | The old estimate was 5 times too low for Malayalam (18 for 97 tokens), 4 times for Hindi and 3.6 times for numbers. |
| Fix | `elvyn_reply.h`, `elvyn_llama.cpp`, `NativeReplyStream.kt`, `GenerationSessionController.kt`, `TextSafety.kt` | - | See BUG-043. |
| Native host tests | `./scripts/native_host_tests.sh` | 0 | 3 of 3 pass. |
| Unit tests | All modules against the Android 16 classes, outside the Android build | 0 | 90 tests, 0 failed (74 before). |
| Device | `adb` not available | - | No device tests run. |

## 2026-12-27 — Chat Turns (AUD-010, 011, 020, 027)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Fix | `ChatTurnPlanner.kt`, `GenerationSessionController.kt`, `MainViewModel.kt`, `WorkModes.kt` | - | See BUG-044. |
| Unit tests | All modules against the Android 16 classes, outside the Android build | 0 | 97 tests, 0 failed (90 before). |
| Device | `adb` not available | - | No device tests run. |

## 2026-12-27 — Stored Data (AUD-013, 015, 022, 024, 036)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Fix | `ElvynSchema.kt`, `ElvynDatabaseHelper.kt`, `ElvynDatabaseRepository.kt`, `MemoryEngine.kt`, `ToolPolicyExecutor.kt`, `ElvynFactoryResetManager.kt`, `MainViewModel.kt`, `TextSafety.kt` | - | See BUG-045 and ADR-022. |
| Unit tests | All modules against the Android 16 classes, outside the Android build | 0 | 115 tests, 0 failed (97 before). |
| Measurement | Old and new triggers on host SQLite, 20,000 messages | 0 | Autosave of a reply 9.8 ms to 0.15 ms; deleting a chat of 100 messages 1.7 s to 2 ms. Host numbers, not a phone. |
| Device | `adb` not available | - | No device tests run. The factory reset flow itself has no test here. |

## 2026-12-27 — Files, Backups and Downloads (AUD-012, 017, 023, 026, 029)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Fix | `ResumableDownload.kt`, `ModelStorageManager.kt`, `ElvynStorageLayout.kt`, `LocalDocumentParser.kt`, `SafeFiles.kt`, `ExportCrypto.kt`, `OfflineNetworkGate.kt`, `MainViewModel.kt` | - | See BUG-046. |
| Unit tests | All modules against the Android 16 classes, outside the Android build | 0 | 126 tests, 0 failed (115 before). |
| PDF check | The PDF library on the host with the self-test files | 0 | `owner-locked.pdf` opens and allows copying text; `password.pdf` is refused. |
| Device | `adb` not available | - | No device tests run. No real download from Hugging Face was made with this code yet; the emulator self-test does one. |

## 2026-12-27 — Screens (AUD-016, 025, 028)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Fix | `MainActivity.kt`, `ChatScreen.kt`, `ProjectsAndMemoryScreens.kt`, `MarkdownRenderer.kt`, `MainViewModel.kt` | - | See BUG-047. |
| Unit tests | All modules against the Android 16 classes, outside the Android build | 0 | 128 tests, 0 failed (126 before). |
| Device | `adb` not available | - | No phone run. The emulator workflow opens Memory, presses Back and watches a reply grow. |

## 2026-12-27 — Open-Source Licences (AUD-019)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Texts | Licence files in the pinned llama.cpp, the PDFBox 2.0.27 jar, the Bouncy Castle jar, SQLCipher's licence page and the Unicode licence in the JDK | 0 | 12 entries, 35 KB, about 9 KB in the APK. |
| Unit tests | All modules against the Android 16 classes, outside the Android build | 0 | 130 tests, 0 failed (128 before). |
| Device | `adb` not available | - | The screen has not been opened on a device. |

## 2026-12-27 — A Smaller App (ADR-023)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Measurement | `scripts/apk_size_report.py` on the unsigned release of `main` at `714ed20` | 0 | 32,879,998 bytes: 13.6 MB native for emulators, 12.8 MB native for phones, 4.5 MB code, 1.6 MB PDF character maps and fonts. |
| Comparison | The engine alone, arm64, five ways in CI | 0 | As before 9.43 MB plus 1.25 MB C++ runtime. Exports hidden and runtime inside 7.24. Cold parts for size 6.94. With link-time optimisation 6.37. |
| Result | CI build of the branch | 0 | Phone APK 14,158,098 bytes, 57% smaller. No screen, model type, document type or language removed. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-27 — Faster Maths And Stop (ADR-024)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Comparison | `llama-bench` on an ARM server in CI, 4 threads, 8 builds, 4 models | 0 | See ADR-024. KleidiAI stays; matrix instructions add nothing for the catalog models. |
| Fix | `elvyn_cpu.cpp`, `fast_cpu.cmake`, `exports.map`, `elvyn_prompt_cache.cpp`, `elvyn_llama.cpp` | - | See BUG-048. |
| Native tests | `scripts/native_host_tests.sh` on x86 and in CI on ARM | 0 | 4 of 4. |
| Real models | `scripts/check_mode_models.sh` in CI on ARM, with the fast library | 0 | All three load, answer sensibly and reuse the first question. Writing 13.9 (Everyday), 19.5 (Coding) and 16.0 (Pentest) tokens a second on that server, not a phone. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-27 — First Emulator Runs (T-046)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Run 1 | SQLCipher tests and the self-test on Android 14, x86_64, in CI | 1 | Start, documents, model download, restart and factory reset passed. **Every long reply hung.** The cause was in the unmerged reply fixes (pull request 5), never in `main`: the engine wrapped its stream in a flow that was collected on the thread native code blocks. |
| Fix | `LlamaCppEngine.replyStream` | - | `BlockingProducerStreamTest` now runs the engine's own stream. It fails with the wrapper and passes without. |
| Run 2 | The same | 1 | 300 tokens arrived in 301 updates; Stop took 26 ms before and during a reply. Two checks failed: a test PDF with a wrong encoding, corrected, and BUG-049. |
| PDF library | The Android build of PDFBox under Robolectric on the host | 0 | Reads the corrected Chinese, Japanese and Korean file. |

## 2026-12-27 — A Head Start For The Next Message (ADR-025)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Finding | The emulator self-test | 1 | The second message of a chat read 325 of 399 tokens: the whole last reply. |
| Change | `readAhead` in the engine, coordinator and `GenerationSessionController` | - | See ADR-025. |
| Tests | Unit tests outside the Android build; native host tests | 0 | 136 and 4, 0 failed. |
| Size | CI build with the fast maths (ADR-024) | 0 | Phone APK 15,452,510 bytes, 53% smaller than the 32,879,998 it started from. |
| Emulator | Android 14 self-test in CI | 0 | All passed. The second message reused 368 of 388 tokens, and its first word came after 0.9 s. Before, it reused 74 of 399. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-27 — Projects And Chats (AUD-014, AUD-018)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Decision | Owner | - | Search every project and name it; ask about the chats each time (ADR-026). |
| Tests | Unit tests outside the Android build | 0 | 138, 0 failed (136 before). |
| Device | `adb` not available | - | No phone run. |

## 2026-12-27 — A Test Version For The Phone

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Decision | Owner | - | Asked for an installable test version, knowing that the repository is public and that a later one needs an uninstall. |
| Change | `-Pelvyn.testVersion`, `test-version.yml` and two scripts | - | "ELVYN Test" (`com.elvyn.app.test`): the code of the release, signed with a key that exists for one run only. |
| Result | `test-version.yml` on commit `5a06c36` | 0 | 15,477,106 bytes, SHA-256 `7a649cf94341ab073eb12b716f4b07fb5cbf3f717aa4b5406e329338ba8e8ab4`, arm64 only, signature v2. The same file installed and opened on an Android 14 emulator with ARM translation, and opened again after a restart. No model was loaded there. |
| Device | `adb` not available | - | No phone run yet. |

## 2026-12-27 — Faster replies: cores, heat and memory

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Limit | Data sheets and a teardown of the phone | - | LPDDR4X memory: at most about 12 tokens a second for a 2.74 GB model, whatever the software does. |
| Trials | llama.cpp v1.2.0 with the app's maths on GitHub's ARM server | 0 | Guessing ahead in nine setups: none faster (ADR-028). |
| Change | `elvyn_speed_tuner`, `elvyn_cores`, heat and memory limits, Speed Check | 0 | ADR-027. |
| Host tests | `elvyn_speed_tuner_test`, `elvyn_cores_test`, `elvyn_prompt_cache_test` | 0 | All pass on x86. |
| Models | Five models that use a part of themselves per word, same server and prompts | 0 | Ling 3.0 Tiny writes about 2.6 times as fast as the Everyday model. Added to the catalog (ADR-029). |

## 2026-12-27 — Downloads In The Background (BUG-054)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Report | Owner, first run on the phone | - | A model download fails when the app is left. |
| Tests | Unit tests outside the Android build | 0 | 149, 0 failed (138 before). |
| Emulators | `scripts/emulator_download_test.sh` in CI | 0 | Passed on Android 9, 13, 14 and 16 with commit `a8b55d4`: the 1.9 GB file went on in every step and matched its digest. Before the second job, Android 14 did not continue after a killed process. |
| Repeats | The same test, several times on Android 14 | 1 | `b300015` sometimes stayed stopped after a second kill. Cause in ADR-031. |
| Comparison | Five kills with the screen off, old and new app | 0 | `b300015`: up to 225 s until it went on, and once not within 240 s. `ccff859`: 35 of 35 kills recovered in 4 to 100 s (5 runs on Android 14, 2 on Android 16), and opening the app continued the download in all 7 runs. |
| Device | `adb` not available | - | The fix has not run on the phone. |

## 2026-12-28 — A Model That Fits The Phone (BUG-055)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Decision | Owner | - | "Build everything that is good for this app", from a ranked list of improvements. |
| Change | `ModelFit`, `LastExit`, `WorkModes.standIns`, Library, introduction and download question | - | ADR-032. |
| Tests | Unit tests outside the Android build | 0 | All pass. A first version claimed more than the rule keeps; the test over all phone sizes caught it. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Good Models For Small Phones

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Trials | Five small models on GitHub's ARM server | 0 | Table in ADR-034. |
| Change | Two catalog models, lazy reading, more kinds of models, early refusal | - | ADR-034, BUG-057. |
| Tests | Unit tests outside the Android build | 0 | 152, all pass. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Replies That Finish When You Leave (BUG-056)

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | `ReplyService`, `GenerationSessionController`, `MainActivity`, manifest | - | ADR-033. |
| Tests | Unit tests outside the Android build | 0 | All pass, 4 of them new. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Photos

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Trial | Qwen3.5 4B with its F16 photo reader on GitHub's ARM server | 0 | Read a newspaper page correctly. |
| Change | Engine (`elvyn_photos`, `elvyn_photo_reader`), schema version 4, reader download, chat screen | - | ADR-035. |
| Tests | Unit tests outside the Android build, native prompt and cache tests | 0 | 169 unit tests, all pass. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Voice

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | `VoiceInput`, `ReadAloud`, `SpokenText`, chat screen, settings | - | ADR-036. |
| Tests | Unit tests outside the Android build | 0 | 174, all pass, 5 of them new. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Easier To Use, Share And Lock

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | 48 dp targets, live regions, `SharedInput`, `AppLock`, `LockScreen`, manifest | - | ADR-037. |
| Tests | Unit tests outside the Android build; the whole app compiled against Compose outside Android | 0 | 177, all pass, 3 of them new. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Search In Every Script, And Old Chats That Go On At Once

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Fault | Two Hindi words that differ in a vowel sign, searched in the old tables | - | Both found for either word (BUG-058). |
| Change | Schema version 5, search without spaces, `PromptCache::pack`, `ChatKeeper`, `SavedChats`, `SealedFile` | - | ADR-038. |
| Tests | Unit tests outside the Android build; native prompt cache tests; the whole app compiled against Compose outside Android | 0 | 189 unit tests, all pass, 12 of them new; 0 native failures. |
| Trial | Six small models for search by meaning on GitHub's ARM server | 0 | granite-embedding-107m-multilingual (121 MB, Apache-2.0) found the right note for 8 of 8 questions in English, Hindi and Malayalam, over a mix of languages. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Search By Meaning

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | `elvyn_meaning`, `MeaningEngine`, `Meanings`, schema version 6, download, search sheet, Settings | - | ADR-039. |
| Tests | Unit tests outside the Android build; the whole app compiled against Compose outside Android | 0 | 197, all pass, 8 of them new. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — The App Is Called Coco Pocket AI

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | Texts on every screen, notifications, prompts, scripts and live documents; new CI job `upgrade` | - | ADR-040. Records of the past keep the old name. |
| Tests | Unit tests outside the Android build; the whole app compiled against Compose outside Android | 0 | 200, all pass, 3 of them new. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Actions That Wait For A Tap

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | `ActionFinder`, `OfferedActionCard`, a note to the model, one permission (`SET_ALARM`) | - | ADR-041. |
| Tests | Unit tests outside the Android build; the whole app compiled against Compose outside Android | 0 | 208, all pass, 8 of them new. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Questions For The Night

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | `NightWork`, `NightJobService`, `NightDialog`, schema version 7; `TurnPrompt` and `ElvynContainer.loadModel` taken out of `MainViewModel`, so that both ways of answering share them | - | ADR-042. |
| Tests | Unit tests outside the Android build; the whole app compiled against Compose outside Android | 0 | 215, all pass, 7 of them new. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Passing A Model On

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | `ModelSharing`, imports are recognised by their SHA-256, second copies are not kept | - | ADR-043. |
| Tests | Unit tests outside the Android build; the whole app compiled against Compose outside Android | 0 | 218, all pass, 3 of them new. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Plain Words

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | About 200 texts reworded, `Words`, `Details`, `sizeText`; sizes in GB and MB as in Android's settings; `scripts/plain_words.py` in the static checks | - | ADR-044. |
| Tests | Unit tests outside the Android build; the whole app compiled against Compose outside Android; static checks | 0 | 222, all pass, 4 of them new. |
| Device | `adb` not available | - | No phone run, and nobody has looked at the new layout yet. |

## 2026-12-28 — More Languages

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | About 590 texts moved from the code to `strings.xml`; `say` and `sayMany`; Hindi and Malayalam as drafts; Android's language choice for one app | - | ADR-045. |
| Tests | Unit tests outside the Android build; the whole app compiled against Compose outside Android; static checks | 0 | All pass, 3 of them new; the texts of the tests come from the same file as those of the app. |
| Device | `adb` not available | - | No phone run. The self-test in CI opens two screens in each language. |

## 2026-12-28 — Gemma For Everyday

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | Everyday's default model is Gemma 4 E2B; thinking of Qwen3.5 and Gemma 4 told apart from the answer | - | ADR-046, BUG-061. |
| Tests | Unit tests outside the Android build; `elvyn_prompt_test`; the whole app compiled against Compose outside Android; static checks | 0 | All pass, 4 of them new. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Coco From The Owner's Pictures

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Change | Mascot, launcher icon and status bar icon replaced by Coco; faces for thinking, speaking, listening, happy and sorry; four poses | - | ADR-047. |
| Tests | `CocoPicturesTest` and the drawing code outside the Android build; static checks | 0 | 7 of 7 pass. The code was drawn off screen in every mood, on dark and light, and looked at. |
| Device | `adb` not available | - | No phone run. The self-test in CI takes pictures of each new screen. |
| Change | Coco turns a little as the phone tilts or a finger moves | - | ADR-048. |
| Tests | `CocoReliefTest` and `CocoPicturesTest` outside the Android build; all poses and faces drawn at five tilts and looked at | 0 | 15 of 15 pass. |

## 2026-12-28 — No fixed limits for replies and questions

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Report | The owner: "Also output token will limit quickly and input too" | - | Replies ended at 1024 tokens, questions at about 4,000 (BUG-062). |
| Change | Room by phone and model, replies that go on, long messages read in parts, summaries, Continue | - | ADR-049. |
| Tests | Unit tests, whole app compiled and `elvyn_prompt_test` outside the Android build; static checks | 0 | 267 unit tests pass, 35 more than before. |
| Real models | `check_mode_models.sh` now also goes on with a begun reply and measures chats of 4096, 8192 and 16384 tokens | - | Runs in CI on an ARM server. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Coco's own voice

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Report | The owner: "Can it generates images and generate voice and things like that", then "Build both" | - | This is the voice. Pictures are a branch of their own. |
| Trial | Supertonic 3, Kokoro, Kitten and Piper on a cloud computer, rated by UTMOS and written down by Whisper | 0 | Supertonic: near Kokoro, no GPL part, English and Hindi. |
| Change | `elvyn_voice`, `VoiceEngine`, `NaturalVoice`, download, ten voices in Settings | - | ADR-050. |
| Tests | New unit tests outside the Android build; `elvyn_voice_check` with the makers' weights on x86; static checks | 0 | All pass. Six steps take about 0.36 s for a second of speech with 2 threads and 0.23 s with 4 on that computer. |
| Real model | `check_mode_models.sh voice-supertonic-3` on GitHub's ARM server | 0 | All 718 tables are the makers' own. Six steps take 0.08 s for a second of speech with 2 threads. |
| Emulator | The optimised app downloads the voice, reads a text, stops a long one and removes the voice | 0 | 0.7 s for a second of speech, without fast maths. |
| Device | `adb` not available | - | No phone run. |

## 2026-12-28 — Coco makes pictures

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Ask | The owner: "Can it generates images and generate voice and things like that", then "Build both" | - | The voice is ADR-050. |
| Comparison | Four models, 12 requests, PyTorch on an ARM server in CI | 0 | MiniT2I compact chosen, ADR-051. |
| Change | Picture engine, download, chat, share and save | - | [PICTURES](PICTURES.md). |
| Tests | `elvyn_pictures_test`; unit tests and the whole app compiled outside the Android build | 0 | 323 unit tests pass. |
| Real model | `check_picture_model.sh` with 12 requests on an ARM server with KleidiAI | 0 | 6.0 to 6.1 s each, at most 550 MB. |
| Device | `adb` not available | - | No phone run. |
| Emulator | `emulator_picture_test.sh` on Android 14 in CI, with the real download | 0 | Pictures of 26 s, one stopped, one in Hindi, one finished with the screen off, one made again after a kill, one shared, one saved. |

## 2026-12-28 — The voice and pictures in one app

| Step | Command / Action | Exit | Summary |
|---|---|---:|---|
| Ask | The owner: "One app with both", for one new public test version | - | `feature/natural-voice` and `feature/make-pictures` joined, both additions kept everywhere. |
| Found | With replies read aloud, the reply to a picture was taken for one that goes on | - | Its first words would have been left out. It is read only once the picture is there. |
| Tests | Unit tests and the whole app compiled outside the Android build | 0 | 337 unit tests pass. |
| Emulator | New steps in `emulator_picture_test.sh`: the voice, a picture and the chat model in one sitting | - | Runs in CI. |
