# ELVYN Autonomous Build Pack (historical)

> The original instructions used to start the project, kept for reference. The app now exists: start with the root `README.md`.

This is the execution and maintenance companion for the ELVYN Local Android AI engineering blueprint.

It is designed for Claude Code, Gemini CLI, Antigravity/agy, Codex, or another capable repository agent. `AGENTS.md` is the cross-agent operating contract; `CLAUDE.md` points Claude Code to the same contract. `MASTER_PROMPT.md` is the one-time autonomous build instruction. `MAP.md` is the living repository and runtime map.

## Required source material

Keep the following three source files available to the coding agent:

1. **`ELVYN Local Android AI Blueprint.pdf` (58 pages)** — primary technical blueprint. It contains the product requirements, hardware analysis, runtime and model research, memory architecture, system architecture, agent/security design, QA and the original implementation roadmap.
2. **`ELVYN Design Reference Integration.pdf` (32 pages)** — visual-integration addendum. It supersedes the original blueprint's incomplete Document F and updates the Phase 0 / Phase 9 asset tasks and Document J. It is an addendum, not a replacement for the 58-page technical blueprint.
3. **`elvyn-design-reference-pack (1).zip`** — mandatory authoritative visual and source asset pack. The ZIP wins over any conflicting or incomplete descriptions in either PDF. Extract it and inspect the actual files before implementing UI.

The two PDFs without the ZIP are insufficient for faithful branding. The ZIP without the technical blueprint is insufficient for the product architecture.

Optional but strongly recommended when continuing an existing implementation:
- The current ELVYN Android source repository (including the complete Git history and working tree).
- Current debug APK and/or test APK, if one exists.
- Device benchmark logs and previous bug reports.

## How to start

1. Put the PDFs and ZIP in the repository root under `reference/` or make them available to the agent. Do not package them inside the APK.
2. Extract the ZIP to `design-reference/elvyn-design-reference-pack/` (or document the actual path in `MAP.md`). Do not alter the source assets.
3. Copy this pack's files into the repository root, preserving the `docs/`, `playbooks/`, and `prompts/` directories.
4. Open the repository with your coding agent and submit `MASTER_PROMPT.md` as the primary task.
5. Connect the Nothing Phone (2a) Plus over USB with USB debugging enabled for physical-device tests. If it is unavailable, the agent must complete all possible host/emulator tests and mark device-only checks as BLOCKED, not passed.

## Operating model

- The agent works autonomously through all internal phase gates when evidence supports proceeding. It does not ask for approval after every phase.
- Human approval remains mandatory for destructive data changes, publishing, pushing to remotes, production signing/release, purchases, external account actions, or anything outside the repository/device test scope.
- If blocked by missing hardware, unavailable credentials, inaccessible sources, or an unresolved high-impact product choice, the agent records the blocker, saves a resumable handoff and continues other independent work.
- Never claim success without command output, test results, device measurements or other verifiable evidence.

## Living documents

The coding agent must maintain these documents throughout implementation:

- `MAP.md` — current module, dependency, data-flow, lifecycle and file map.
- `docs/STATUS.md` — current phase, completed work, blockers and next actions.
- `docs/WORKLOG.md` — chronological execution log with commands and results.
- `docs/DECISIONS.md` — architecture/design decision records and deviations.
- `docs/BUGS.md` — bug register with reproduction, root cause, fix and regression test.
- `docs/TEST_MATRIX.md` — required tests, latest results and evidence links.
- `docs/KNOWN_LIMITATIONS.md` — verified limitations and deferred work.
- `docs/SECURITY_MODEL.md` — threat model, trust boundaries and security controls.

These are operational documents, not paperwork. Keep them concise, current and useful for the next debugging session.
