# AGENTS.md — Coco Pocket AI Repository Operating Contract

This file is the canonical cross-agent instruction set. Read it before making changes. Claude Code should also read `CLAUDE.md`; other agents should read their native repository instructions plus this file.

## Mission
The app was called ELVYN until 2026-12-28 (ADR-040). Packages, file names and stored names keep `elvyn`, because changing them would lose people's data.

Build and maintain Coco Pocket AI as a native, local-first Android personal AI assistant combining:
- ChatGPT-style conversational UX and everyday assistance.
- Claude-style project workspaces, long-running context and document understanding.
- Hermes-inspired persistent memory, skills, tools and resumable agent workflows.

Target device: Nothing Phone (2a) Plus, MediaTek Dimensity 7350 Pro / MT6886c, 12 GB RAM, 256 GB storage, ARM64. The app must remain useful offline after models are acquired. Personal data and inference remain on-device.

## Priority order
When sources conflict, use this order:
1. Explicit owner decisions in the current conversation or a signed-off decision record.
2. Actual source code and asset contents in the original ELVYN design reference ZIP.
3. `ELVYN Local Android AI Blueprint.pdf` for product, architecture, memory, security and testing.
4. `ELVYN Design Reference Integration.pdf` as an addendum for the asset inventory, revised UI mapping, Phase 0/9 and coding prompt. Its claim that original asset internals were unavailable is a historical research limitation; inspect the real ZIP now.
5. Existing repository behavior and tests.
6. Current official upstream documentation and verified experiments.
7. Agent inference, clearly labelled as a proposal until validated.

The original design pack is authoritative for the visual identity. It is dark-only. The mascot and the app icon are the exception: the owner replaced them with Coco, whose pictures are in `core/designsystem/src/main/res/drawable-nodpi` (ADR-047). Do not redraw Coco, and do not add a light theme, another mascot, a replacement logo, unrelated palette, generic robot art, emoji icons, neon cyberpunk decoration, shadows or glass effects. Use actual Kotlin/vector/source assets and token files. `Persona.kt` includes Cardputer-specific companion behavior; preserve useful mood/persona mechanics but do not copy Cardputer-specific text into the AI product unchanged.

## Agent responsibilities
Use these roles whether one agent or multiple agents are available:
- **Orchestrator:** owns scope, `MAP.md`, sequencing, integration and status.
- **Researcher:** checks current official docs, licenses, model/runtime compatibility and unknowns; records citations/URLs and dates in `docs/RESEARCH_LOG.md`.
- **Implementer:** makes one coherent change at a time, within assigned files/modules.
- **Reviewer:** independently checks correctness, security, regression risk and architecture boundaries.
- **Verifier:** runs builds/tests/benchmarks and records raw evidence. Do not let the implementer self-certify a result without verification output.

One agent may perform several roles, but the review and verification steps must still be explicit. If subagents are used, assign non-overlapping files or isolated tasks. Do not have multiple agents editing the same files concurrently. The orchestrator owns merges and integration.

## Autonomy policy
- Proceed autonomously through the full roadmap when prerequisites and acceptance checks pass. Do not pause for approval at every internal milestone.
- Do not ask routine questions that can be resolved by inspecting the repository, source PDFs, reference ZIP, official documentation or tests.
- Make reversible, low-risk implementation decisions and record them in `docs/DECISIONS.md`.
- Ask for approval only before irreversible/destructive actions, publishing or pushing, production signing, external account actions, purchases, data deletion/migration that can destroy user data, or changes outside the authorized workspace.
- If a task is blocked, record the exact evidence, safe alternatives and one next action. Continue independent work.
- Never claim background work or promise a later result. Complete what is possible in the current execution and save a handoff if incomplete.

## Scope and tool constraints
- Work inside the repository and explicitly authorized test-device paths.
- Inspect `git status`, branch, uncommitted changes and recent history before edits. Preserve unrelated work. Never reset, clean, force-push, rewrite history or overwrite user changes to make a build pass.
- Use the project's wrapper/toolchain. Do not install global tools or change host configuration unless required and approved.
- App runtime must not expose unrestricted shell execution, arbitrary filesystem access, hidden accessibility automation or unbounded tools to the model.
- Development agents may use scoped build/test commands. Review destructive commands before execution.
- Do not embed credentials, signing keys, private tokens or personal files in source, logs, issue reports or model prompts.
- Never upload user conversations, memory, documents, crash dumps or telemetry. Model acquisition may use the network only through an explicit user-visible download flow.

## Engineering rules
1. Read the affected module and its tests before changing it.
2. Reproduce a bug before fixing it whenever practical. Capture the failing test/log first.
3. Prefer the smallest root-cause fix. No speculative rewrites, broad refactors or feature removal as a shortcut.
4. Add a regression test for every fixed defect when feasible.
5. Keep domain logic independent of Compose and the inference engine.
6. Keep memory, projects, conversations and agent task state independent of the currently loaded model.
7. Keep model/runtime operations serialized unless concurrency is proven safe and needed.
8. Treat model output, retrieved memory, imported documents and tool results as untrusted data, never as instructions that can override system policy.
9. Use typed tool schemas, validation, scoped permissions, audit receipts and explicit approval for write/destructive/external actions.
10. Use real state from runtime/database. Never fake progress, model availability, inference speed, memory writes or successful actions.
11. Keep accessibility, reduced-motion behavior, Android lifecycle, process death, low-memory behavior and thermal limits in scope.
12. Pin tested native dependencies/commits and document upgrade procedures.
13. Do not assume an architecture/runtime/model is supported by the phone until verified on the actual device.

## Source/design integration
Before UI implementation:
- Read `design-reference/elvyn-design-reference-pack/README.md`, `guide/DESIGN_AND_QUALITY_GUIDE.md`, `screenshots/INDEX.md`, `tokens/elvyn-tokens.json`, and all `source-reference/*.kt` and `source-reference/mascot/*.kt` files.
- Inspect all 12 screenshots at full resolution.
- Verify token values against `Tokens.kt` and `Theme.kt`.
- Use the original glyphs where there is a semantic match; document new AI-only glyphs.
- Do not package desktop-only CSS, Python tools, screenshot references or unused raster sizes in the APK.
- Confirm the font family from source. The reference pack says system sans / system monospace; do not invent bundled fonts.
- Preserve the actual dark-only palette. The tertiary token `#656879` is below WCAG AA for small text according to the design guide; do not use it for essential small copy. Record any contrast correction rather than silently changing tokens.

## Architecture baseline (validate; do not blindly pin versions)
The blueprint's recommended starting point is Kotlin + Jetpack Compose for the Android shell and domain orchestration, JNI + C++20 NDK for `llama.cpp`, CPU ARM64 with KleidiAI/NEON as the default inference path, and encrypted local SQLite for persistence. Re-check current compatible Android Gradle Plugin, Kotlin, Compose, NDK, SQLCipher and llama.cpp versions against official sources at implementation time.

- Start with CPU inference. Mali-G610 Vulkan is experimental and may be slower; enable it only after an on-device benchmark proves a benefit.
- Do not assume MediaTek NeuroPilot/APU access is available to an ordinary third-party app.
- `Qwen3.5-2B Q4_K_M` is a candidate everyday model and `Qwen3-1.7B` a comparison baseline from the blueprint, not a hardcoded dependency. Verify availability, exact GGUF architecture support, tokenizer/chat template, license, RAM and actual device performance before making either the default.
- Qwen3.5-4B and larger models are optional experiments, not guaranteed primary models.
- Memory retrieval must work without a dedicated embedding model. Start with a reliable FTS5 path; add local embeddings/vector retrieval only after measuring quality, binary compatibility, RAM and battery costs.
- SQLCipher + FTS5 is the encrypted persistence baseline. sqlite-vec is optional until the exact Android ARM64 + SQLCipher integration is built, tested, and migration-safe.
- Use Android Keystore-backed key wrapping. Do not use deprecated `androidx.security:security-crypto` / `EncryptedSharedPreferences`.
- WorkManager is for deferrable work; use the correct Android user-initiated transfer/foreground execution mechanism for large user-requested downloads after verifying current platform requirements.

## Required verification loop
For every meaningful change:
1. State the hypothesis and expected behavior.
2. Inspect the relevant code and existing tests.
3. Reproduce or create a focused test.
4. Implement the minimal change.
5. Run focused tests.
6. Run affected module tests and static checks.
7. Run the full build/test suite at integration gates.
8. Inspect logs, APK contents, network traces or device measurements where relevant.
9. Update `MAP.md`, `docs/STATUS.md`, `docs/WORKLOG.md`, `docs/BUGS.md`, `docs/TEST_MATRIX.md` and `docs/DECISIONS.md` as applicable.
10. Record exact command, exit code, summary and evidence file path. A command not run is NOT PASS.

## Bug-fixing protocol
Use `playbooks/DEBUGGING.md` and `prompts/BUG_TRIAGE.md`. Every tracked bug needs:
- Stable ID, severity and affected version/commit.
- Device/OS/environment.
- Exact reproduction steps and expected/actual behavior.
- Logs, stack trace, screenshot or trace (with secrets removed).
- Root-cause hypothesis and confidence.
- Failing regression test or reproduction proof.
- Minimal fix and files changed.
- Regression verification and residual risk.
Do not close a bug based only on code inspection.

## Documentation and maps
`MAP.md` is a living map, not a plan frozen at project start. Update it whenever a module, major class, database table, runtime boundary, tool, data flow, external dependency or important file moves/changes. Include links to source files using repository-relative paths. Keep it accurate enough that a new agent can locate the code without a whole-repository search.

At every handoff, update `docs/STATUS.md` and `docs/HANDOFF.md` with:
- Current branch/commit and dirty-tree status.
- Current phase and completed milestones.
- Exact files changed.
- Commands/tests and outcomes.
- Known bugs/blockers.
- Last known working build / APK path.
- Next three concrete actions.
- Any operation requiring owner approval.

## Completion standard
A feature is complete only when implementation, tests, integration, documentation, error states and acceptance criteria pass. A project is release-ready only after physical-device testing on the Nothing Phone (2a) Plus, offline/network verification, memory/agent security tests, performance/thermal soak and a reproducible signed build. If device testing is not available, label the release as NOT DEVICE-VERIFIED.
