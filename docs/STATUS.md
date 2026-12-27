# ELVYN Status

## Current (2026-12-27, with work modes and Forget)

- **Verdict:** ready for device testing, not release-ready. Nothing in this revision has run on a device.
- **Work modes:** a chat can be Everyday, Coding or Pentest, each with its own model (ADR-019). The three models match the catalog, load with the pinned llama.cpp and answer on a CI computer ([run](https://github.com/craycrosair/elvyn-android/actions/runs/52117442781)). Their speed and memory use on the phone are unknown.
- **Reply start:** a follow-up message reads only the newest part of the chat, also on Qwen3.5 (ADR-020, BUG-042). Checked with the real models on a CI computer ([run](https://github.com/craycrosair/elvyn-android/actions/runs/52118699895)); the time saved on the phone is not measured.
- **Verified in CI:** all 56 unit tests of `main` and both native tests; the Forget fix adds 18 more ([CI run](https://github.com/craycrosair/elvyn-android/actions/runs/52118699901)); debug, unsigned release and AndroidTest APKs build; lint passes with 0 errors (25 warnings per variant at the last local run).
- **CI:** passing ([first good run](https://github.com/craycrosair/elvyn-android/actions/runs/52105740177)). A fresh clone also builds locally with the same commands.
- **Audit:** every tracked file reviewed, 35 findings. The critical streaming deadlock (AUD-001) is fixed, along with AUD-002 (Forget), AUD-003 (control-token injection), 004, 005, 006, 030 and 034.
- **Forget (AUD-002):** "Forget …" now lists matches and deletes what the owner confirms (ADR-018). Host-tested; the card and the delete have not run on a device.
- **Replies:** Stop, odd characters, prompts that do not fit and empty replies are handled honestly (BUG-043). Regenerate, double taps and failed saves behave (BUG-044). Host-tested only.
- **Open and high:** none. The medium findings are next.
- **Blocked:** device tests need a phone or emulator; signing needs owner approval.
- **Next:** [NEXT_WORK](NEXT_WORK.md). **Findings:** [CODE_AUDIT_MATRIX](CODE_AUDIT_MATRIX.md). **Builds:** [BUILD_AND_RELEASE](BUILD_AND_RELEASE.md).

---

*Below: the status recorded before the audit. Its test counts, hashes and Git state are superseded.*


**Release Readiness Verdict (2026-12-27):** **READY FOR PHYSICAL-DEVICE TESTING — NOT YET RELEASE-READY** (All host gates, builds, lint, dependency resolution, and security/manifest audits pass; live SQLCipher instrumentation execution, Factory Reset/residency E2E, and Nothing Phone (2a) Plus benchmarks remain pending ADB hardware.)

**Verification Status:**
- **IMPLEMENTED / COMPILED:** **YES** (`:app:assembleDebug`, unsigned `:app:assembleRelease`, and `:core:database:assembleDebugAndroidTest` all pass; dual-ABI `arm64-v8a` + `x86_64` `libelvyn_llama.so`, 15/15 JNI exports, 16 KB ELF + `zipalign -P 16` PASS)
- **HOST-TESTED:** **YES** (`42/42` JVM unit tests passing, `fail=0 err=0 skip=0`; host SQLite proof confirmed V1→V2 FTS5 migration fix & rollback; `:app:lintDebug` `0` errors / `25` warnings; `:app:lintRelease` `0` errors / `6` warnings; release manifest audited to only `INTERNET` + `ACCESS_NETWORK_STATE` + `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`)
- **ANDROIDTEST EXECUTED:** **PENDING ADB DEVICE** (`database-debug-androidTest.apk` compiled cleanly with `androidx.test:runner:1.7.0`, containing 3 tests including real SQLCipher V1→V2 migration + rollback)
- **EMULATOR-TESTED:** **STALE (2026-12-26 pre-edit)** (`adb devices -l` empty; `<emulator-ip>` unreachable)
- **PHYSICAL-DEVICE-VERIFIED (Nothing Phone 2a Plus):** **NO** (`NOT DEVICE-VERIFIED`)
- **PERFORMANCE-VERIFIED:** **NO** (harness ready at [scripts/benchmark_device.sh](../scripts/benchmark_device.sh); zero device measurements fabricated)

**Last updated:** 2026-12-27  
**Repository state:** Uncommitted working tree (no Git commits created)  
**Latest verified builds (host):**
- Debug APK (`arm64-v8a` + `x86_64`): `app/build/outputs/apk/debug/app-debug.apk` (`69,036,450 B`, SHA-256 `38089baef406536fce41a7fb7442ed5d26c75c0bc9f27d5788e2fde6bd4892cf`)
- Release APK (unsigned, R8 full mode, 217 entries): `app/build/outputs/apk/release/app-release-unsigned.apk` (`32,798,078 B`, SHA-256 `b69d70892b8d3d7b49ac3afdce071e143dd314c256b106c9097f3f85af87d8bd`, **NOT SIGNED**)
- Database AndroidTest APK (`3` instrumented tests): `core/database/build/outputs/apk/androidTest/debug/database-debug-androidTest.apk` (`16,610,941 B`, SHA-256 `9ac767c78048b686725b0a6579266b4e1f62443d63d3802e1488ee158eb98158`)

## Completed in Physical Device Validation & Release Readiness Gate (2026-12-27)
- [x] **Fixed CRITICAL V1→V2 FTS5 migration collision (`BUG-030`):** Reproduced `IntegrityError` when inserting after deleting a V1 row; updated `ElvynSchema.V1_TO_V2_MESSAGES_MIGRATION` to preserve `rowid` and rebuild `messages_fts`, wrapped `onUpgrade` in explicit transaction + `PRAGMA foreign_key_check`, proved migration & rollback on host SQLite, and added real SQLCipher V1→V2 test to `SqlCipherInstrumentedTest`.
- [x] **Stripped unused WorkManager permissions & boot receivers (`BUG-031`):** Removed unused `androidx.work:work-runtime-ktx` from `app/build.gradle.kts`, eliminating `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE`, `WorkManagerInitializer`, and 7+ boot/constraint receivers from release APK (`223` -> `217` entries, debug `-2.38 MB`).
- [x] **Hardened residency PID-reuse safety & multi-activity lifecycle (`BUG-032`, `BUG-033`):** Added unique per-process `processInstanceId` UUID to `ModelResidencyRecord` and replaced non-atomic activity counter with synchronized `startedActivityTokens` set.
- [x] **Hardened generation durability & UI reattachment (`BUG-034`, `BUG-035`):** Filtered duplicate `streamingPlaceholderMessageId` during mid-stream reattachment, added `dirtySinceCheckpoint` + placeholder insert check, and added `suspend fun cancelAndAwait()` called before SQLCipher close / WAL checkpoint in Factory Reset & `Unload & Exit`.
- [x] **Resolved actionable release lint warnings:** Fixed `ObsoleteSdkInt` (`mipmap-anydpi-v26/` -> `mipmap-anydpi/`) and both `MonochromeLauncherIcon` warnings (`ic_launcher_monochrome.xml` derived verbatim from authoritative mascot path); `:app:lintRelease` dropped `9` -> `6` warnings (`0` errors); `:app:lintDebug` dropped `28` -> `25` warnings (`0` errors).
- [x] **Resolved `androidx.test:runner:1.7.0` & compiled AndroidTest APK:** `:core:database:assembleDebugAndroidTest` (`3` tests) and `:app:lintDebug` both succeeded cleanly.
- [x] **Prepared reproducible device benchmark harness:** Added executable [scripts/benchmark_device.sh](../scripts/benchmark_device.sh).

## Remaining Blockers
1. **No ADB device or emulator connected:** `adb devices -l` empty and `<emulator-ip>` unreachable; live execution of `SqlCipherInstrumentedTest` (3 tests), residency/eviction/restore, `Unload & Exit`, `Factory Reset`, cold-start/KV-prefix/profile benchmarks, IME, and `tcpdump` offline capture must run on hardware.
2. **Release signing:** `app-arm64-v8a-release-unsigned.apk` remains intentionally unsigned pending explicit owner approval.
