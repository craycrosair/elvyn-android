# Claude Handoff

Last updated 2026-12-27, when the repository was created. For the commit, use `git log`.

**CI works.** The first successful run was [52105740177](https://github.com/craycrosair/elvyn-android/actions/runs/52105740177) on commit `7ba8061`, 2026-12-27: both jobs passed, the build in 19 minutes. The run before it was refused because of an account billing problem while the repository was private; that may return if it is made private again.

**1. Overview.** Coco Pocket AI is a local-first Android assistant. See [README](../README.md).

**2. Structure.** One app and nine core modules. See [MAP](../MAP.md).

**3. Architecture.** See [ARCHITECTURE](ARCHITECTURE.md) and the subsystem documents it links.

**4. State.** Chat, models, projects, memory, documents, tools, settings, onboarding and factory reset are implemented. Verdict: ready for device testing, not release-ready.

**5. Build and test results (2026-12-27).** 149 unit tests and 4 native tests pass. The default build makes one APK for phones and one for emulators. Sizes and hashes are in [BUILD_AND_RELEASE](BUILD_AND_RELEASE.md).

**6. Defects.** 36 findings. All high and medium ones are fixed. None of the fixes has run on the phone.

**7. Blocked tests.** Everything that needs the phone: see NEXT_WORK section 1. Packet capture and benchmarks too.

**8. Device status.** No phone was attached. The emulator workflow runs the SQLCipher tests and the optimised app from first start to factory reset (`scripts/emulator_self_test.sh`), and leaves, closes and kills the app during a download (`scripts/emulator_download_test.sh`).

**9. Native limits.** CPU only, one model and one reply at a time, one blocking native thread. See [NATIVE_INFERENCE](NATIVE_INFERENCE.md).

**10. What only the phone can prove.** That the fast maths library loads there, Keystore behaviour, speed, heat, memory pressure and keyboard layout.

**11. Priorities.** [NEXT_WORK](NEXT_WORK.md).

**12. Read first.** `AGENTS.md`, `CLAUDE.md`, this file, `docs/NEXT_WORK.md`, `docs/CODE_AUDIT_MATRIX.md`, `docs/BUGS.md`, `docs/TEST_MATRIX.md`. Then the code: `ElvynContainer.kt`, `MainViewModel.kt`, `LlamaCppEngine.kt`, `ElvynDatabaseRepository.kt`.

**13. Build.**

```bash
export JAVA_HOME=/path/to/jdk-21 ANDROID_HOME=/path/to/Android/Sdk
./scripts/bootstrap_native.sh
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

**14. Test.**

```bash
./scripts/static_checks.sh
./gradlew test
./scripts/native_host_tests.sh                       # prompts, cache, Stop, maths; no SDK needed
./gradlew :app:lintDebug :app:lintRelease
./gradlew :core:database:connectedDebugAndroidTest   # needs a device
```

**15. Safe workflow.** Branch, reproduce, fix, test, update documents, open a pull request. See [DEVELOPMENT_WORKFLOW](DEVELOPMENT_WORKFLOW.md). The repository is public, so check every push for private data. Ask the owner before signing, publishing, changing access or deleting data.

## Opening task for the next session

> Read `AGENTS.md`, `CLAUDE.md`, `docs/CLAUDE_HANDOFF.md` and `docs/NEXT_WORK.md`. Run `./scripts/bootstrap_native.sh` and `./gradlew test` and confirm 149 tests pass. If the phone is attached, do NEXT_WORK section 1. Work on a branch and report what you verified and what you did not.
