# Build and Release

## Requirements

| Tool | Version |
|---|---|
| JDK | 21 (must include `javac`; sources target Java 17) |
| Android SDK | Platform 36, build-tools 36 |
| NDK / CMake | 28.2.13676358 / 3.31.6 |
| Gradle | 9.5.0 through `./gradlew`, checksum pinned |

The first build needs internet for Gradle, libraries, llama.cpp and KleidiAI. Allow several GB of disk space.

## From a fresh clone

```bash
export JAVA_HOME=/path/to/jdk-21
export ANDROID_HOME=/path/to/Android/Sdk     # or set sdk.dir in local.properties
./scripts/bootstrap_native.sh                # required: fetches pinned llama.cpp
./gradlew test
./gradlew :app:assembleDebug
```

## Commands

| Purpose | Command | Output |
|---|---|---|
| Unit tests | `./gradlew test` | `*/build/reports/tests/` |
| Native host tests | `./scripts/native_host_tests.sh` | terminal |
| Debug APKs | `./gradlew :app:assembleDebug` | `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk` for phones, `app-x86_64-debug.apk` for emulators |
| Unsigned release APKs | `./gradlew :app:assembleRelease` | `app/build/outputs/apk/release/app-arm64-v8a-release-unsigned.apk` for phones, `app-x86_64-release-unsigned.apk` for emulators |
| Size of an APK, by part | `./scripts/apk_size_report.py <apk>` | terminal |
| Instrumented test APK | `./gradlew :core:database:assembleDebugAndroidTest` | `core/database/build/outputs/apk/androidTest/debug/` |
| Instrumented tests | `./gradlew :core:database:connectedDebugAndroidTest` | needs a device |
| Lint | `./gradlew :app:lintDebug :app:lintRelease` | `app/build/reports/` |
| One ABI only | add `-Pelvyn.abis=x86_64` | one APK with the plain name, such as `app-debug.apk` |

Debug builds use the id `com.elvyn.app.debug`, so they install beside a release build.

## Test version for a phone

`.github/workflows/test-version.yml` builds the optimised app for phones as "Coco Pocket AI Test" (`com.elvyn.app.test`), checks the APK with `scripts/check_test_version.sh`, installs and starts that same file on an emulator that translates ARM code, and keeps it for one day. It runs only when it is started by hand or when a branch named `test-version/…` is pushed, and only after the owner asked for one: the repository is public, so anyone signed in to GitHub can download the file.

It is signed with a key that the build machine makes for that run and then loses. A later test version therefore cannot replace it: it has to be uninstalled first, which deletes its chats and models. A real release needs the owner's own key.

## Permissions of a release

`INTERNET`, `ACCESS_NETWORK_STATE`, and AndroidX's own receiver permission. For model transfers in the background (ADR-031): `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `RUN_USER_INITIATED_JOBS`, `POST_NOTIFICATIONS`, `WAKE_LOCK`. Publishing on Google Play would need a declaration for the data sync service.

## Last verified local build: 2026-12-27

One command, JDK 21, exit 0, 5 min 34 s:

```bash
./gradlew test :app:assembleDebug :app:assembleRelease :core:database:assembleDebugAndroidTest :app:lintDebug :app:lintRelease --continue --console=plain
```

| Check | Result |
|---|---|
| Unit tests | 45 of 45 passed, 0 skipped |
| Lint | 0 errors, 25 warnings in each variant: 20 about newer versions, 3 `TrustAllX509TrustManager` from Bouncy Castle, 1 `OldTargetApi`, 1 `ChromeOsAbiSupport` |
| Native libraries | 8 of 8 aligned to 16 KB; 15 JNI exports on both ABIs |
| Release permissions | `INTERNET`, `ACCESS_NETWORK_STATE`, and AndroidX's own receiver permission |

| APK | Bytes | SHA-256 |
|---|---|---|
| Debug | 69,036,450 | `3957cde76525a857ce97c6faa22ee063ec250618e43d3b46579457a1e0944422` |
| Release, unsigned | 32,798,078 | `cf7d2d74454861fc747c6321d104e8dbd616c9987372215f7a5d873adcb09c0c` |
| Database instrumented tests | 16,741,051 | `5514e6b2e1a1ba8041478b1c5b4cb30e69c9f3a233168edb56a3f79f986ce2c7` |

Hashes identify these local files. Builds are not proven reproducible, so another machine may produce different ones. APKs are not committed.

Earlier notes list 6 release lint warnings. That run was offline, where lint skips its checks for newer versions.

## Release

R8 and resource shrinking are on, with rules in `app/proguard-rules.pro`. The release APK is **unsigned on purpose**. Signing and publishing need the owner's explicit approval, and keys must never enter the repository. See [RELEASE_CHECKLIST](RELEASE_CHECKLIST.md) and [NEXT_WORK](NEXT_WORK.md).
