# Coco Pocket AI

*Called ELVYN until 2026-12-28. The code and stored files keep that name.*

A private AI assistant for Android that runs open-weight language models on the phone itself. Chats, memory, projects and documents stay on the device in an encrypted database.

**Status: alpha (`0.1.0-alpha1`).** It builds and passes its unit tests. It has not been verified on the target phone, a Nothing Phone (2a) Plus, and there is no signed release.

## What it does

- **Local chat** with streaming replies, Markdown, regenerate and stop, using llama.cpp
- **Modes**: Everyday, Coding and Pentest, each answering with its own model
- **Models**: a catalog of 14 GGUF models, custom HTTPS links, or import from a file
- **Projects** with their own instructions, chats, documents and memories
- **Memory** you can review, edit, pin and delete
- **Documents**: text, Markdown, code, JSON, CSV, DOCX and PDFs that contain text
- **Tools** with typed inputs, run from the app, with approval for destructive ones
- **Offline by default**: only model downloads you start use the network

Known defects and limits are listed openly in the [audit](docs/CODE_AUDIT_MATRIX.md) and [limitations](docs/KNOWN_LIMITATIONS.md).

## Build

You need JDK 21, Android SDK 36, NDK 28.2.13676358 and CMake 3.31.6.

```bash
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=/path/to/Android/Sdk
./scripts/bootstrap_native.sh
./gradlew test
./gradlew :app:assembleDebug
```

The APK appears in `app/build/outputs/apk/debug/`. Model weights are not included; get one inside the app. More in [Build and release](docs/BUILD_AND_RELEASE.md).

## Architecture

A Compose app over nine core modules. Kotlin talks to llama.cpp through a small JNI layer, and data lives in SQLCipher with a key protected by the Android Keystore. Start with [Architecture](docs/ARCHITECTURE.md).

## Documentation

| Topic | Document |
|---|---|
| Current status | [STATUS](docs/STATUS.md) |
| What to do next | [NEXT_WORK](docs/NEXT_WORK.md) |
| Repository map | [MAP](MAP.md) |
| Security and privacy | [SECURITY_AND_PRIVACY](docs/SECURITY_AND_PRIVACY.md) |
| Tests | [TEST_MATRIX](docs/TEST_MATRIX.md) |
| Decisions | [DECISIONS](docs/DECISIONS.md) |
| Contributing | [CONTRIBUTING](CONTRIBUTING.md) |
| Working with Claude | [CLAUDE.md](CLAUDE.md), [CLAUDE_HANDOFF](docs/CLAUDE_HANDOFF.md) |

## Licence

No project licence has been chosen, so no reuse rights are granted. Third-party components keep their own licences: see [assets](docs/ASSET_AND_LICENSE_INVENTORY.md) and [dependencies](docs/DEPENDENCY_INVENTORY.md). Models have their own terms.
