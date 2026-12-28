# Coco Pocket AI Handoff

> **Superseded.** The current handoff is [CLAUDE_HANDOFF](CLAUDE_HANDOFF.md). The record below is from the release gate that preceded the audit and is kept for history.

## Release readiness gate, 2026-12-27

- **Date/time:** 2026-12-27T12:08+05:30
- **Repository path:** `<repo>`
- **Repository Git status:** Uncommitted working tree (no Git commits created; all prior modifications preserved)
- **Release Gate Verdict:** **READY FOR PHYSICAL-DEVICE TESTING — NOT YET RELEASE-READY**
- **Latest host-verified builds:**
  - Debug APK (`arm64-v8a` + `x86_64`): `app/build/outputs/apk/debug/app-debug.apk` (`69,036,450 B`, SHA-256 `38089baef406536fce41a7fb7442ed5d26c75c0bc9f27d5788e2fde6bd4892cf`, `zipalign -P 16` PASS)
  - Release APK (unsigned, R8 full mode, 217 entries): `app/build/outputs/apk/release/app-release-unsigned.apk` (`32,798,078 B`, SHA-256 `b69d70892b8d3d7b49ac3afdce071e143dd314c256b106c9097f3f85af87d8bd`, `zipalign -P 16` PASS, **NOT SIGNED**)
  - Database AndroidTest APK (3 tests): `core/database/build/outputs/apk/androidTest/debug/database-debug-androidTest.apk` (`16,610,941 B`, SHA-256 `9ac767c78048b686725b0a6579266b4e1f62443d63d3802e1488ee158eb98158`)

## Defects Confirmed & Fixed in Release Gate
1. **`BUG-030` (Critical):** Fixed V1→V2 `messages_fts` rowid collision (`INSERT INTO messages_v2(rowid, ...)` + FTS5 rebuild) + wrapped `onUpgrade` in explicit transaction + `PRAGMA foreign_key_check` (verified on host SQLite + rollback proof; real SQLCipher test compiled in `SqlCipherInstrumentedTest`).
2. **`BUG-031` (Medium/Security):** Removed unused `androidx.work:work-runtime-ktx`, eliminating `WAKE_LOCK`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE`, `WorkManagerInitializer`, and boot receivers from the release APK.
3. **`BUG-032` (High):** Added unique per-process UUID `processInstanceId` to eliminate PID-reuse risk in `EVICTED_BY_SYSTEM` detection.
4. **`BUG-033` (Medium):** Replaced non-atomic activity counter with synchronized `startedActivityTokens` set for multi-activity lifecycle safety.
5. **`BUG-034` (High):** Eliminated duplicate streaming placeholder display on UI reattachment, checked placeholder insert result, and gated 1.5s DB checkpoints on `dirtySinceCheckpoint`.
6. **`BUG-035` (High):** Added `suspend fun cancelAndAwait()` so Factory Reset & `Unload & Exit` wait for streaming DB finalization before closing SQLCipher / checkpointing WAL.
7. **Lint:** Fixed `ObsoleteSdkInt` (`mipmap-anydpi/`) and both `MonochromeLauncherIcon` warnings (`ic_launcher_monochrome.xml`). `:app:lintRelease` **0 errors / 6 warnings**; `:app:lintDebug` **0 errors / 25 warnings**.

## Verification Evidence
- `42/42` JVM unit tests PASS (`fail=0 err=0 skip=0`).
- `:core:database:assembleDebugAndroidTest` PASS (`androidx.test:runner:1.7.0` resolved cleanly).
- Dual-ABI `libelvyn_llama.so`: 15/15 JNI symbols on both ABIs; all 8 `.so` libs `LOAD 0x4000`; `zipalign -P 16` PASS; 709 R8 keep seeds; 0 PQC / 0 disallowed entries.
- Permissions: ONLY `INTERNET`, `ACCESS_NETWORK_STATE`, `DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION`.
- Network boundary: `openConnection()` strictly confined to `OfflineNetworkGate.kt:37,90`; zero banned APIs (`System.exit`, `killProcess`, `security-crypto`, `onTaskRemoved`).
- Device/emulator: **NOT CONNECTED** (`adb devices -l` empty; `<emulator-ip>` unreachable).

## Next Three Concrete Actions
1. Connect Nothing Phone (2a) Plus (or boot LDPlayer), install `app-debug.apk` and `database-debug-androidTest.apk`, and execute `am instrument -w com.elvyn.core.database.test/androidx.test.runner.AndroidJUnitRunner` (expect `OK (3 tests)` including real SQLCipher V1→V2 migration + rollback).
2. Execute `scripts/benchmark_device.sh`, live background residency / eviction / restore, `Unload & Exit`, long Unicode multi-turn streaming, and disposable-profile Factory Reset tests; record real measurements in `docs/DEVICE_BENCHMARKS.md`.
3. Run physical-device `tcpdump` offline capture, 2-hour thermal/battery soak, and request explicit owner approval before release signing.
