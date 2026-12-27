# ELVYN Physical Device Benchmark Record & Test Procedures

> **Honesty rule:** Measurements in Section 1–4 are reserved strictly for the physical Nothing Phone (2a) Plus (`MT6886c` / Dimensity 7350 Pro, 12 GB RAM, 256 GB storage). No device measurements are fabricated here (`NOT RUN` until physically collected). Host measurements and analytical estimates are isolated in Section 5.

## 1. Device/build record (NOT RUN — no ADB device connected)
- Date/time:
- Device model / SKU: Nothing Phone (2a) Plus (`MT6886c`)
- Android version / API:
- Build fingerprint:
- RAM variant / memory info:
- Storage free before test:
- Battery percentage / temperature before test:
- App version / Git commit:
- llama.cpp commit and build flags: `v1.2.0` (`7b923e60af99239b876f33c192b736623ab573cf`), `GGML_CPU_KLEIDIAI=ON`, `GGML_OPENMP=OFF`, `GGML_VULKAN=OFF`

## 2. Model record
- Model name / repository:
- Exact GGUF filename:
- SHA-256:
- License:
- Architecture / parameter count:
- Quantization:
- Context size:
- KV cache type:
- Thread configuration:
- Backend (CPU / Vulkan experimental):

## 3. Physical Device Measurements
| Run | Load time (s) | Prompt tokens | Prompt eval (tok/s) | Time to first token (s) | Decode (tok/s) | Peak PSS/RSS (MB) | Max thermal status/temp | Battery delta | Outcome |
|---:|---:|---:|---:|---:|---:|---:|---|---:|---|
| 1 | — | — | — | — | — | — | — | — | NOT RUN |
| 2 | — | — | — | — | — | — | — | — | NOT RUN |
| 3 | — | — | — | — | — | — | — | — | NOT RUN |

## 4. Two-Hour Soak Test (NOT RUN)
- Duration:
- Workload (chat, project retrieval, memory extraction, document search):
- Starting/ending battery:
- Peak temperature/thermal state:
- Sustained decode throughput:
- Model unload/reload events:
- Crashes/ANRs/OOM:
- Notes:

---

## 5. Host-Measured Metrics vs. Analytical Estimates (NOT Device Measurements)

### 5.1 Host-Measured Build, Packaging & Unit Suite Timings (Measured on x86_64 host, 2026-12-26)
| Metric | Measured Host Value | Scope / Conditions |
|---|---:|---|
| Total JVM unit test suite execution | `1.143s` (26/26 tests at that time) | `test --rerun-tasks` across 9 tested modules |
| Memory retrieval benchmark (`MemoryBenchmarkEvalTest`) | `0.112s`; **Recall@3 = 1.0 (6/6)**; **0** cross-project leaks | Deterministic 6-query corpus over `FakeStore` (NOT SQLCipher FTS5 on phone) |
| GGUF fuzz & header tests (`GgufFuzzTest` + `GgufMetadataParserTest`) | `0.053s` (150 random + 5 hostile headers + valid headers) | Pure-Kotlin header parser |
| Export crypto roundtrip + tamper (`SecurityCoreTest` + `SecurityHardeningTest`) | `0.286s` (50k PBKDF2 iterations + AES-256-GCM) | Host JCA provider |
| Debug APK (`app-debug.apk`) | `55,825,214 B` (`53.24 MiB` / `55.75 MB` zip-compressed vs `91.77 MB` baseline) | 13 DEX (`40.58 MB`), 4 `.so` (`12.81 MB`), 0 BouncyCastle PQC entries |
| Release APK (`app-release-unsigned.apk`) | `19,041,023 B` (`18.16 MiB` / `18.97 MB` zip-compressed) | R8 minified 1 DEX (`4.39 MB`), 4 stripped `.so` (`12.81 MB`), resources `0.10 MB` |

### 5.2 Analytical RAM-Fit Estimates (`GgufMetadataParser.estimateRamFit`, ESTIMATE ONLY)
Assumes 12,288 MiB total RAM (`5,529 MiB` usable budget at 45% headroom), `ctx = 4096`, `550 MiB` runtime overhead, and conservative GQA floor (`kv / 4`):

| Candidate Model | File Size (MiB) | Est. Weights (MiB) | Est. KV Cache (MiB) | Est. Runtime (MiB) | Est. Total (MiB) | Fit Label |
|---|---:|---:|---:|---:|---:|---|
| `Qwen3-1.7B Q4_K_M` | `1056` | `1056` | `224` | `550` | `1830` | `COMFORTABLE` (**ESTIMATE ONLY**) |
| `Qwen3.5-2B Q4_K_M` | `1221` | `1221` | `192` | `550` | `1963` | `COMFORTABLE` (**ESTIMATE ONLY**) |
| `Qwen3.5-2B Q8_0` | `1918` | `1918` | `192` | `550` | `2660` | `COMFORTABLE` (**ESTIMATE ONLY**) |

### 5.3 LDPlayer Emulator Measurements (`x86_64`, NOT Physical Hardware)
- **Emulator environment:** LDPlayer (`V2329A`), Android `14` (API `34`), primary ABI `x86_64`, CPU flags `sse4_1/sse4_2/popcnt` (no AVX/AVX2/FMA), `MemTotal=8150700 kB`, `ctx=4096`, `threads=4`, native backend `x86_64 SSE4.2` (`KleidiAI=0`).
- **Note:** Emulator CPU decode throughput is heavily throttled by missing host AVX2/FMA instructions and emulator scheduling; these numbers do NOT predict physical Nothing Phone (2a) Plus Dimensity 7350 Pro + KleidiAI performance.

| Model | Load Time (ms) | Prompt Tokens | Prefill (ms / tok/s) | Decode Tokens | Decode (ms / tok/s) | Peak RSS (MiB) |
|---|---:|---:|---|---:|---|---:|
| `Qwen3-0.6B (Q4_K_M)` (Turn 1) | `1545` | `185` | `3676 ms` (`50.3 tok/s`) | `14` | `12640 ms` (`1.1 tok/s`) | `887` |
| `Qwen3-0.6B (Q4_K_M)` (Turn 2) | `1545` | `164` | `3379 ms` (`48.5 tok/s`) | `9` | `7513 ms` (`1.2 tok/s`) | `887` |
| `Dolphin-3.0-Llama3.2-1B (Q4_K_M)` | `1553` | `143` | `5874 ms` (`24.3 tok/s`) | `38` | `69310 ms` (`0.5 tok/s`) | `880` |
| `Qwen3-0.6B (Q4_K_M)` (Switch back) | `1346` | — | — | — | — | `824` (after unload+reload) |

---

## 6. Actual-Device Verification Procedures (Nothing Phone 2a Plus)

### Setup & Clean Re-install
```bash
adb devices -l
# Clean any crashed state from prior debug APK before installing fixed APK:
adb uninstall com.elvyn.app.debug || true
adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
adb logcat -c
adb shell monkey -p com.elvyn.app.debug -c android.intent.category.LAUNCHER 1
adb logcat -d -s ElvynLlama AndroidRuntime SQLiteDatabase | head -n 120
```
Expected: Zero `FATAL EXCEPTION`, zero `SQLiteException` (`PRAGMA secure_delete`), `ElvynHero` renders on Chat screen.

### A. Model Loading and Switching
1. Push test GGUF files to `/sdcard/Download/` (`adb push Qwen3.5-2B-Q4_K_M.gguf Qwen3-1.7B-Q4_K_M.gguf /sdcard/Download/`).
2. In **Library -> Models -> Import local .gguf**, import `Qwen3.5-2B-Q4_K_M.gguf`; record SHA-256 and architecture metadata.
3. Tap **Load & switch** (runs load + smoke test). Record `loadTimeMs` and `rssMbAfterLoad` shown in Library / Settings.
4. Import `Qwen3-1.7B-Q4_K_M.gguf` and tap **Load & switch**. Verify in `adb logcat -s ElvynLlama` that `Unloaded model and freed native context` logs **before** the second `Loaded model successfully` (no double-peak RAM).

### B. TTFT and Tokens/Second
1. With `Qwen3.5-2B-Q4_K_M` loaded (`ctx=4096`, `threads=4`, `maxTokens=256`, `temp=0.6`), run 3 identical prompts (e.g. `"Explain SQLCipher WAL mode in 5 bullet points."`) after a cold load and 2 warm turns.
2. Record directly from each assistant bubble's telemetry footer: `in <promptTokens> (<preSpeed> tok/s) • out <decodeTokens> (<decSpeed> tok/s) • TTFT <ttftMs> ms • peak <peakRssMb> MiB`.
3. Repeat with `Qwen3-1.7B-Q4_K_M.gguf` and record median & range in Section 3.

### C. Peak RSS and KV Cache Usage
1. Before loading model, capture baseline: `adb shell dumpsys meminfo com.elvyn.app.debug | grep -E "TOTAL|Native Heap|Private Dirty"`.
2. Load model at `ctx=4096` and run a 2,000-token prompt; capture `dumpsys meminfo com.elvyn.app.debug` and compare `VmRSS` / `VmHWM` in Settings Diagnostics.
3. Repeat at `ctx=8192` to measure real KV-cache delta vs. `GgufMetadataParser.estimateRamFit`.

### D. Thermal Throttling
```bash
# Poll thermal status & SoC skin/CPU sensors every 30s during 20-turn & 2-hr soak:
adb shell "while true; do date; dumpsys thermalservice | grep -E 'Current Status|mValue'; cat /sys/class/thermal/thermal_zone*/temp 2>/dev/null | paste -sd,; sleep 30; done"
```
Record whether decode `tok/s` drops >20% or Android thermal status hits `MODERATE`/`SEVERE`.

### E. Battery Consumption
```bash
adb shell dumpsys batterystats --reset
# Run 2-hour mixed workload (chat, memory extraction, FTS5 doc search) unplugged
adb shell dumpsys battery | grep -E "level|temperature|voltage"
adb shell dumpsys batterystats com.elvyn.app.debug | grep -E "Estimated power use|Uid u0a"
```

### F. Memory Persistence After Force-Stop & Instrumented Encryption Check
1. Send `"Remember Atlas uses ARM64 KleidiAI"` in Chat; confirm DB receipt appears.
2. Force-stop app: `adb shell am force-stop com.elvyn.app.debug`.
3. Relaunch app; verify memory appears in **Memory** tab and retrieves in Chat.
4. Run live SQLCipher + Keystore + cascade-safe upsert instrumented test:
```bash
adb install -r -t core/database/build/outputs/apk/androidTest/debug/database-debug-androidTest.apk
adb shell am instrument -w com.elvyn.core.database.test/androidx.test.runner.AndroidJUnitRunner
```
Expected: `OK (3 tests)` verifying non-plaintext DB header, wrong-key failure, cascade-safe upsert, zero cross-project leaks, and `PRAGMA foreign_keys=1` + `PRAGMA secure_delete=1`.

### G. Offline Packet Capture
1. Keep Strict Offline Mode = `true`.
2. Start local packet capture (`PCAPdroid` on-device VPN capture or isolated test Wi-Fi AP running `sudo tcpdump -i wlan0 -nn host <phone_ip>`).
3. Exercise Chat, Projects, Memory export/import, Document import/search, Agent tools, and Settings for 10 minutes.
4. Verify **0 bytes** outbound DNS/TCP/UDP/HTTPS from `com.elvyn.app.debug`.
5. Then press Download on one catalog entry in **Library** and confirm ONLY `huggingface.co` + allowlisted HF CDN (`*.hf.co` / `*.cloudfront.net`) HTTPS requests occur, and stop cleanly if revoked/cancelled.

### H. UI Responsiveness & Visual Parity
```bash
adb shell dumpsys gfxinfo com.elvyn.app.debug reset
# Scroll long Markdown responses + stream tokens + rotate screen + open IME keyboard
adb shell dumpsys gfxinfo com.elvyn.app.debug framestats | head -n 60
```
Check: `Janky frames < 5%`, `90th/95th percentile < 16ms`, composer remains visible above IME (`adjustResize` + `imePadding`), zero horizontal clipping, and capture screenshots (`adb exec-out screencap -p > screen.png`) to compare against `design-reference/elvyn-design-reference-pack/screenshots/`.

### I. Reproducible Harness (`scripts/benchmark_device.sh`)
Run once the Nothing Phone (2a) Plus (or LDPlayer) is connected via ADB:
```bash
./scripts/benchmark_device.sh com.elvyn.app.debug com.elvyn.app.MainActivity
```
Captures raw device properties, 3-run `am start -W` cold-start timings, idle `dumpsys meminfo`, `dumpsys thermalservice` + thermal zones, and resets `gfxinfo` for interactive streaming/scroll capture under `docs/benchmark_runs/<timestamp>/`. Zero physical-device numbers are pre-populated until captured on hardware.
