# Debugging Playbook

## 1. Preserve state
- Capture `git status`, branch, commit, changed/untracked files.
- Do not reset, clean or overwrite user changes.
- Capture app version, build variant, device, Android/API and active model/configuration.

## 2. Reproduce
- Write exact steps, expected and actual behavior.
- Reproduce on the narrowest layer possible: pure unit test, repository test, instrumentation, emulator, physical phone.
- Capture sanitized logcat, stack trace, native stderr/tombstone, database state or network trace as relevant.
- Create a deterministic failing test or a minimal reproduction.

## 3. Diagnose
- Build a causal chain from symptom to root cause.
- Inspect the last known working commit and related changes.
- Check lifecycle, thread/dispatcher, JNI ownership, memory pressure, database migration, project scope and state restoration where relevant.
- Distinguish confirmed root cause from hypotheses.

## 4. Fix
- Make the smallest safe change.
- Add or update regression coverage.
- Avoid unrelated refactoring.
- Do not mask failure with retries, delays, ignored exceptions or weaker tests unless the behavior is justified and documented.

## 5. Verify
- Run the regression test first, then affected module tests, then broader tests.
- Repeat on the failing device/path.
- Check adjacent features for regression.
- Update `docs/BUGS.md`, `docs/TEST_MATRIX.md`, `docs/WORKLOG.md`, `MAP.md` and `docs/DECISIONS.md` as applicable.

## 6. Close
A bug may be `Verified-closed` only with exact passing evidence. Otherwise use `Fixed-unverified` and state what is missing.
