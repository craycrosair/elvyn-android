# Dependency Inventory

Versions come from `gradle/libs.versions.toml`, the wrapper and `third_party/llama.cpp.pin`. Licences marked † were read from the published POM or licence file on 2026-12-27; the others are the projects' well-known licences and should be confirmed before distribution.

## Shipped in the app

| Dependency | Version | Used for | Licence |
|---|---|---|---|
| llama.cpp / ggml | v1.2.0 (`7b923e60`) | Inference | MIT † |
| nlohmann/json, others vendored by llama.cpp | with llama.cpp | JSON, templates | MIT; see `third_party/llama.cpp/licenses` |
| KleidiAI | v1.32.0 (arm64 only, in `libelvyn_fast.so`) | CPU kernels | Apache-2.0 and BSD-3-Clause † |
| LLVM libc++ (`c++_static`, inside the native libraries) | NDK 28.2 | C++ runtime | Apache-2.0 with LLVM exception |
| sqlcipher-android | 4.22.0 | Encrypted database | Zetetic BSD-style licence, **attribution required** † |
| androidx.sqlite | 2.7.0 | Database API | Apache-2.0 † |
| pdfbox-android | 2.0.27.0 | PDF text | Apache-2.0 † |
| Bouncy Castle (through PDFBox) | 1.72 | PDF decryption | Bouncy Castle Licence † |
| Compose BOM, Material 3 | 2025.12.01 | UI | Apache-2.0 |
| core-ktx, activity-compose, lifecycle, navigation-compose | 1.17.0, 1.12.0, 2.9.4, 2.9.7 | Android | Apache-2.0 |
| Kotlin stdlib, coroutines, serialization-json | 2.2.10, 1.10.2, 1.9.0 | Language | Apache-2.0 † (serialization) |

`navigation-compose` is a declared dependency but no source file imports it.

## Test only

JUnit 4.13.2 (EPL-1.0 †), androidx.test core and runner 1.7.0, ext-junit 1.3.0, coroutines-test.

## Build only

Gradle 9.5.0 (checksum pinned), Android Gradle Plugin 9.3.1, NDK 28.2.13676358, CMake 3.31.6, JDK 21.

## Declared in the catalog but unused

WorkManager 2.10.5 (removed from the app on purpose, BUG-031), material-icons-extended, Espresso and Compose UI test entries.

## Notes

- Kotlin 2.2.10 is bundled with AGP. Newer coroutines or serialization releases pull an incompatible stdlib (BUG-001).
- AndroidX is held at versions that support compile SDK 36 (BUG-003).
- Lint reports three `TrustAllX509TrustManager` warnings from Bouncy Castle. Coco Pocket AI's own networking uses the platform TLS stack.
- No vulnerability database scan has been run.
- The libraries' own licence files are stripped from the APK because they overwrite each other. `app/src/main/assets/licenses.txt` holds the notices instead and Settings shows them (AUD-019). PdfBox-Android also ships the Liberation Sans font (SIL OFL 1.1), Adobe CMaps, font metrics and glyph lists (BSD style) and Unicode data.
- SQLCipher contains SQLite and LibTomCrypt, both public domain. It does not contain OpenSSL.
