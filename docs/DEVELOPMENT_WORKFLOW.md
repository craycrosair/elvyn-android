# Development Workflow

## Branches

`main` is the integration branch and should always build. Use short-lived `feature/*` and `fix/*` branches. Add `develop` only if parallel work needs it; it does not exist today. No branch protection is configured. Never force-push.

## Before every commit

```bash
export JAVA_HOME=/path/to/jdk-21
./scripts/static_checks.sh
./gradlew test
./scripts/native_host_tests.sh   # after native changes
git status --short      # look for files that should not be there
git diff --staged
```

## Before merging

```bash
./gradlew :app:assembleDebug :app:assembleRelease :core:database:assembleDebugAndroidTest
./gradlew :app:lintDebug :app:lintRelease
```

For native work on an emulator, `-Pelvyn.abis=x86_64` builds one ABI and is much faster.

## With a device

```bash
./gradlew :core:database:connectedDebugAndroidTest
```

Use a test install. Factory reset and instrumentation can delete app data.

## CI

`.github/workflows/ci.yml` runs on pushes to `main` and `develop`, on pull requests and on demand: secret scan, static checks, unit tests, native host tests, all three APK builds and lint. It uses no signing keys, publishes no APKs and has no device tests. Actions are pinned to commit hashes.

**CI works.** The first successful run was [52105740177](https://github.com/craycrosair/elvyn-android/actions/runs/52105740177) on commit `7ba8061`, 2026-12-27: both jobs passed, the build in 19 minutes. The run before it was refused because of an account billing problem while the repository was private; that may return if it is made private again.

## Record keeping

| Change | Update |
|---|---|
| Any session | `docs/STATUS.md`, `docs/WORKLOG.md` |
| Bug found or fixed | `docs/BUGS.md`, and the finding in `docs/CODE_AUDIT_MATRIX.md` |
| Test added or run | `docs/TEST_MATRIX.md` |
| Module, file or boundary moved | `MAP.md`, `docs/ARCHITECTURE.md` |
| Design decision | `docs/DECISIONS.md` |
| Priorities changed | `docs/NEXT_WORK.md` |
