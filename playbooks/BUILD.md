# Coco Pocket AI Build Playbook (Actual Verified Commands)

## Prerequisites
- JDK 21 (`JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64`)
- Android SDK 36 (`platforms/android-36`, `build-tools/36.0.0`, `ndk/28.2.13676358`, `cmake/3.31.6`)
- `local.properties` containing `sdk.dir` and `cmake.dir` (gitignored)
- Pinned `llama.cpp` checkout at `third_party/llama.cpp/` matching `third_party/llama.cpp.pin`:
  ```bash
  ./scripts/bootstrap_native.sh
  ```

## Reproducible Gradle wrapper commands
```bash
# Discover modules
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./gradlew projects --no-daemon

# Run all host JVM unit tests
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./gradlew test --no-daemon

# Build debug APK (compiles llama.cpp v1.2.0 ARM64 + KleidiAI via CMake/NDK 28)
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./gradlew :app:assembleDebug --no-daemon

# Run Android Lint
JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 ./gradlew :app:lintDebug --no-daemon
```

## APK output & verification
- Debug APK: `app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`
- Verify checksum: `sha256sum app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`
- Verify APK contents (no `.gguf`, no PDFs, no reference screenshots, no desktop CSS): `unzip -l app/build/outputs/apk/debug/app-arm64-v8a-debug.apk`
- Verify 16 KB ELF LOAD alignment on `lib/arm64-v8a/*.so`: `readelf -l <extracted.so> | grep -A1 LOAD`
- Install when target phone is connected & authorized:
  ```bash
  adb devices -l
  adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
  ```
