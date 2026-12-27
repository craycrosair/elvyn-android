# Release Playbook

1. Read `docs/RELEASE_CHECKLIST.md` and `docs/KNOWN_LIMITATIONS.md`.
2. Confirm clean/reviewed Git state and approved release commit.
3. Run reproducible build, tests, lint, native ABI verification and dependency/license checks.
4. Verify model weights, PDFs, reference screenshots, design ZIP and development scripts are not packaged.
5. Install the candidate APK on the Nothing Phone (2a) Plus and run smoke, memory persistence, model switch, strict offline, low-memory and thermal checks.
6. Record APK version, SHA-256, build environment, commit and evidence.
7. Do not create production signatures, upload, publish or distribute without owner approval.
8. Record known limitations and whether the APK is physically device-verified.
