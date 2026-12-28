# Coco Pocket AI Status

## Current (2026-12-27, after the clean-up)

- **Verdict:** ready for testing on the phone, not release-ready. A first test version (`5a06c36`) runs on the target phone; the checks in [NEXT_WORK](NEXT_WORK.md) are open.
- **Audit:** 36 findings. All high and medium ones are fixed with tests.
- **Photos:** Everyday, Pentest and Qwen3.5 4B can answer about photos after one more download (ADR-035). Not run on a phone.
- **Coco:** the mascot and the app icon are made of the owner's own pictures, with a face for each thing the app does (ADR-047), and turn a little as the phone tilts (ADR-048). Not seen on a phone.
- **Voice:** speak a message and hear replies, with the offline parts of Android only (ADR-036). Not run on a phone.
- **Coco's own voice:** on request, with a file of 200 MB, replies are read by a natural voice in English, Hindi and 29 other languages, not in Malayalam (ADR-050). Run on an emulator and an ARM server, not on a phone.
- **Use:** 48 dp targets, screen reader support, Share and Ask Coco from other apps, and an app lock (ADR-037). Not run on a phone.
- **Old chats:** go on without being read again, also after a restart (ADR-038). Not run on a phone.
- **Search:** whole words in every script, and Chinese, Japanese and Thai without spaces (BUG-058). Not run on a phone.
- **Search by meaning:** on request, with a file of 121 MB (ADR-039). Not run on a phone.
- **Pictures:** Coco makes them from words, on request, with a download of 655 MB (ADR-051, [PICTURES](PICTURES.md)). Real pictures are made on an ARM server and an emulator in CI. Not run on a phone.
- **Actions:** reminders, alarms, timers, calendar entries and sums from a message, each after a tap (ADR-041). English only. Not run on a phone.
- **Night:** a question can wait until the phone charges, and all documents are read for it on request (ADR-042). Not run on a phone.
- **Passing a model on:** by Android's share sheet, for models under Apache 2.0 (ADR-043). Not run between two phones.
- **Words:** the screens say things in plain words; technical facts are one tap away under Show details (ADR-044). Not seen on a phone.
- **Languages:** the screens are in English, and as unread drafts in Hindi and Malayalam (ADR-045, [LANGUAGES](LANGUAGES.md)). Not seen on a phone.
- **Tests:** 229 unit tests and 4 native tests pass. The native tests also run on an ARM processor in CI. The optimised app runs end to end on an emulator in CI (T-046).
- **Size:** the unsigned release for phones is one APK of its own (ADR-023). See [BUILD_AND_RELEASE](BUILD_AND_RELEASE.md) for the size by part.
- **Speed:** newer phones use maths built for them (ADR-024). Measured on an ARM server only: about 3.5 times faster at reading a prompt, about 1.5 times at writing. A follow-up message reads only its own words, because the last reply is read while nobody waits (ADR-025). After Stop too, nothing old is read again.
- **Speed and safety:** the engine now measures which cores are fastest while it writes, slows down when the phone is hot and loads without its fast copy when memory is short (ADR-027). What was tried and left out is in ADR-028. On an ARM server the kept threads alone write 3 to 15 percent faster. No phone number exists yet; the Speed Check in Settings makes one.
- **Database:** schema version 7 (ADR-022, ADR-035, BUG-058, ADR-039, ADR-042). Upgrading is tested with real SQLCipher files on the emulator.
- **Downloads:** go on when the app is left, closed or killed (ADR-031, T-057). The owner found the defect in the first run on the phone (BUG-054); the fix has not run there.
- **Any phone:** one memory rule (`ModelFit`) decides what is offered, what a mode uses and what is loaded (ADR-032, BUG-055). Not run on a phone.
- **Limits:** none that a normal user meets: the room for a chat follows the phone and the model, replies go on by themselves, long messages are read in parts (ADR-049, BUG-062). Not run on a phone.
- **Small phones:** Everyday uses Gemma 4 E2B, which loads from about 4 GB on (ADR-046). Ternary Bonsai 2 2B and others stand in on smaller phones (ADR-034). Tested on an ARM server only.

- **Replies:** finish after the app was left or the phone locked, with a notification (ADR-033, BUG-056). Not run on a phone.
- **Blocked:** speed, heat, memory and layout on the phone; signing and publishing need owner approval.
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
