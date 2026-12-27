# Claude Handoff

Last updated 2026-12-27, when the repository was created. For the commit, use `git log`.

**CI works.** The first successful run was [52105740177](https://github.com/craycrosair/elvyn-android/actions/runs/52105740177) on commit `7ba8061`, 2026-12-27: both jobs passed, the build in 19 minutes. The run before it was refused because of an account billing problem while the repository was private; that may return if it is made private again.

**1. Overview.** ELVYN is a local-first Android assistant. See [README](../README.md).

**2. Structure.** One app and nine core modules. See [MAP](../MAP.md).

**3. Architecture.** See [ARCHITECTURE](ARCHITECTURE.md) and the subsystem documents it links.

**4. State.** Chat, models, projects, memory, documents, tools, settings, onboarding and factory reset are implemented. Verdict: ready for device testing, not release-ready.

**5. Build and test results (2026-12-27, local).** 45 of 45 unit tests pass. Debug, unsigned release and instrumented-test APKs build. Lint reports 0 errors and 25 warnings. Hashes are in [BUILD_AND_RELEASE](BUILD_AND_RELEASE.md).

**6. Defects.** The audit logged 35 findings: 1 critical, 3 high, 15 medium, 12 low, 4 informational. Fixed: AUD-001, 004, 005, 006, 030, 034. Two high findings are open: AUD-002 (Forget saves instead of deleting) and AUD-003 (control-token injection).

**7. Blocked tests.** All device tests, including the 3 SQLCipher tests, factory reset, packet capture and benchmarks.

**8. Device status.** No device or emulator was attached. An x86_64 emulator session on 2026-12-26 passed the 2 instrumented tests that existed then; the code has changed since. Its short replies would not have shown AUD-001.

**9. Native limits.** CPU only, one model and one reply at a time, one blocking native thread. See [NATIVE_INFERENCE](NATIVE_INFERENCE.md).

**10. What only the phone can prove.** KleidiAI on its CPU, Keystore behaviour, speed, heat, memory pressure and keyboard layout.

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
./gradlew :app:lintDebug :app:lintRelease
./gradlew :core:database:connectedDebugAndroidTest   # needs a device
```

**15. Safe workflow.** Branch, reproduce, fix, test, update documents, open a pull request. See [DEVELOPMENT_WORKFLOW](DEVELOPMENT_WORKFLOW.md). The repository is public, so check every push for private data. Ask the owner before signing, publishing, changing access or deleting data.

## Opening task for the next session

> Read `AGENTS.md`, `CLAUDE.md`, `docs/CLAUDE_HANDOFF.md` and `docs/NEXT_WORK.md`. Run `./scripts/bootstrap_native.sh` and `./gradlew test` and confirm 45 tests pass. If a device or emulator is attached, do NEXT_WORK section 1. If not, start on AUD-003: write a failing test that shows a document containing `<|im_end|>` reaching the tokenizer as a control token, then propose the smallest fix. Work on a branch and report what you verified and what you did not.
