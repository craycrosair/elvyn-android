# ELVYN Optimization Baseline (Phase 0 — Pre-Change Audit)

**Captured:** 2026-12-26  
**Checkpoint archive:** `<appDataDir>/brain/be968d98-a4c1-4a00-b918-ae9eb86d6509/scratch/elvyn-pre-opt-checkpoint.tar.gz` (222 KiB, SHA-256 `8ab6516a6a0059efae20b4656636a2f0b9ab11f77f8b14db978f8dd1160d6451`)  
**Git state:** branch `main`, initial uncommitted working tree (zero prior commits; preserved without reset/clean/stash).  
**Physical device:** NOT CONNECTED (`adb devices -l` returned empty).  
**Design reference pack:** NOW PRESENT — `elvyn-design-reference-pack (1).zip` (SHA-256 `47db0d51f2c4216a8f767ca1d50e1f70c1a1e65afe8a6765c1fc4e12c8496409`), extracted to gitignored `design-reference/elvyn-design-reference-pack/` (61 files, 10 directories; all 12 screenshots, Kotlin/XML sources, JSON tokens, and guide inspected).

## 1. Baseline Build & Test Metrics (HOST-VERIFIED)
| Metric | Baseline value | Evidence |
|---|---:|---|
| Gradle / AGP / Kotlin | 9.5.0 / 9.3.1 / 2.2.10 (built-in) | `gradle/libs.versions.toml` |
| SDK / NDK / CMake | compile/target 36, min 28 / NDK 28.2.13676358 / CMake 3.31.6 | `local.properties`, `app/build.gradle.kts` |
| `llama.cpp` / KleidiAI | `v1.2.0` (`7b923e60...`) / `v1.32.0` | `third_party/llama.cpp.pin` |
| Host JVM unit tests | 17/17 pass (0 fail, 0 skip) | `core/*/build/test-results/` |
| Android Lint (`:app:lintDebug`) | 0 errors, 26 warnings | `app/build/reports/lint-results-debug.html` |
| Debug APK (`app-debug.apk`) | 88 MiB on disk (`91.77 MB` zip compressed / `98.79 MB` uncompressed), 271 entries | SHA-256 `63037e32d5eabff1621f32d79c39b07f4bd02d77a7387f06382d03c35abbd8d8` |
| Debug DEX (12 files) | `72.47 MB` compressed (79% of APK) | Python `zipfile` analysis |
| Native libs (4 `arm64-v8a` `.so`) | `12.81 MB` (`libelvyn_llama.so` `9.40 MB`, `libsqlcipher.so` `2.15 MB`, `libc++_shared.so` `1.25 MB`, `libandroidx.graphics.path.so` `10 KB`) | All `LOAD` segments `0x4000` (16 KB aligned) |
| BouncyCastle PQC `.properties` (7 files) | `4.15 MB` compressed | Transitive from `pdfbox-android:2.0.27.0` |
| PDFBox assets (112 files) | `1.82 MB` compressed | CMaps + `LiberationSans-Regular.ttf` |
| `resources.arsc` + `res/` | `0.48 MB` + `0.01 MB` | Placeholder theme, no launcher icon yet |
| Release APK | NOT YET BUILT / CONFIGURED | — |
| Physical-device benchmarks | NOT DEVICE-VERIFIED | No ADB device connected |

## 2. Baseline Lint Warnings Register (26 warnings)
| Warning ID | Count | Source | Risk | Planned Action |
|---|---:|---|---|---|
| `TrustAllX509TrustManager` | 3 | `org.bouncycastle:bcpkix-jdk15to18:1.72` (transitive from `pdfbox-android`) | Low (unused for TLS; `OfflineNetworkGate` uses platform `HttpsURLConnection`) | Verify dependency graph; keep TLS strictly on platform default, document & exclude unused PQC properties |
| `MissingApplicationIcon` | 1 | `app/src/main/AndroidManifest.xml` | Medium UX | **FIX** in Gate 7 with authentic ELVYN adaptive launcher vectors |
| `OldTargetApi` | 1 | `targetSdk = 36` | Low | Keep SDK 36 (no SDK 37 installed; requires owner approval) |
| `ChromeOsAbiSupport` | 1 | `abiFilters = arm64-v8a` | None (target phone is ARM64) | Deliberate ARM64-only packaging |
| `AndroidGradlePluginVersion` / `GradleDependency` / `NewerVersionAvailable` | 20 | Version catalog | Low | Keep pinned versions aligned with SDK 36 & Kotlin 2.2.10 (do not blindly float!) |

## 3. Prioritized Audit Register (P0–P3)
- **P0-1 (Data loss / integrity):** `ElvynDatabaseRepository` used `CONFLICT_REPLACE` on `memories`, `conversations`, `skills`, and `documents`, which in SQLite executes `DELETE + INSERT` and triggers `ON DELETE CASCADE` — **silently wiping `memory_revisions`, `memory_sources`, `decisions`, `messages`, and `skill_versions` on update!**
- **P0-2 (Native crash / race):** `elvyn_llama.cpp` emitted tokens via JNI `NewStringUTF` (crashes `CheckJNI` on 4-byte UTF-8 emojis/supplementary characters; requires UTF-16 `NewString`), and `nativeGetLastMetricsJson` read metrics without holding `s.mutex`.
- **P0-3 (Security / robustness):** Route redirects and host validation tests through `OfflineNetworkGate` (verify HTTPS downgrade rejection), add strict GGUF/JSON/DOCX fuzz/property tests, verify DOCX text extraction total cap.
- **P1-1 (Chat Compose smoothness):** Coalesce streaming token emissions (~30 ms window, immediate final flush), cache Markdown block parsing (`remember`), add tables/headings/bullets/inline code, add `contentType` + smart scroll-to-bottom (don't yank user reading earlier text), and use `derivedStateOf`.
- **P1-2 (Release size & R8):** Remove `material-icons-extended` (replaced by authentic ELVYN `Glyph.kt` line icons!), exclude unused BouncyCastle PQC `.properties` (4.15 MB), add JNI/SQLCipher/PDFBox R8 keep rules, strip native symbols to separate archive, and build/measure optimized release APK.
- **P1-3 (Agent & DB hardening):** Add `AgentTaskRunner` resumable state machine with crash-resume idempotency tests, SQLCipher WAL checkpoint & integrity check APIs, and `androidTest` instrumented tests (live SQLCipher encryption check, Keystore key wrap, upsert cascade safety).
- **P2-1 (Original ELVYN Design Integration):** Port exact `Tokens.kt`, `Theme.kt` (with WCAG AA accessible tertiary label fix), `Glyph.kt` (14 authentic + minimal matching AI-domain glyphs), `MascotPath.kt`, `Halftone.kt`, `ElvynMascot.kt`, `ElvynHero.kt` (reduced-motion aware), adaptive launcher icons, and AI-domain `ElvynPersona.kt`.
- **P3-1 (Expanded testing & docs):** Add property/fuzz tests, labeled memory recall@k/precision@k evaluation benchmark, update `MAP.md`, `docs/OPTIMIZATION_REPORT.md`, `docs/SECURITY_MODEL.md`, `docs/BUGS.md`, `docs/TEST_MATRIX.md`, `docs/DECISIONS.md`, and `docs/HANDOFF.md`.
