# ELVYN — Universal Autonomous Build Prompt

> Use this as the primary task in Claude Code, Antigravity/agy, Gemini CLI, Codex or another capable repository agent. The agent must first read `AGENTS.md`, `MAP.md`, the supplied PDFs and the original design ZIP.

## Mission

Autonomously build a production-quality Android application named **ELVYN**, a local-first personal AI assistant that combines:
- ChatGPT-like conversational experience: natural chat, streaming, rich answers, files, search, model selection and practical tools.
- Claude-like project intelligence: project workspaces, long-running context, document understanding, project-specific instructions and decision continuity.
- Hermes-inspired agent capabilities: durable memory, skills, typed tools, task planning, resumable workflows and user-controlled autonomy.

This must be a real usable application, not a mockup, demo chatbot, static UI prototype or cloud API wrapper. It must run local open-weight models on the owner's Nothing Phone (2a) Plus and keep personal conversations, files, memory and inference on-device.

## Target hardware and operating limits

- Nothing Phone (2a) Plus (A142P), MediaTek Dimensity 7350 Pro / MT6886c.
- 12 GB physical RAM, 256 GB storage, ARM64.
- Android version on the actual test phone must be detected rather than assumed.
- Design for a conservative resident native inference budget. The 12 GB is shared with Android and other apps.
- Never treat estimated tokens/second, RAM, battery, or thermal figures in research as measured device results.
- Start with CPU ARM64 inference through llama.cpp with KleidiAI/NEON where the pinned build supports it. Vulkan is experimental and must remain off unless a reproducible on-device benchmark shows a real improvement. Do not assume general third-party access to the MediaTek NPU/NeuroPilot.

## Required source inputs

The owner should provide these in `reference/` or otherwise make them readable:

1. `ELVYN Local Android AI Blueprint.pdf` — primary 58-page engineering/product blueprint.
2. `ELVYN Design Reference Integration.pdf` — 32-page visual integration addendum, including revised Document F, screen matrix, Phase 0/9 changes and updated coding-agent instructions.
3. `elvyn-design-reference-pack (1).zip` — mandatory original brand and source asset pack.

The two PDFs are complementary. The 32-page addendum updates the visual integration contract; it does not replace the technical blueprint. The actual ZIP is the final authority for tokens, mascot, Kotlin source, glyphs and screenshots. If the ZIP is missing or cannot be extracted/read, continue non-visual architecture work but do not invent or finalize branded UI. Record a hard visual blocker.

When the ZIP is present, inspect every file required by the addendum, including `README.md`, `guide/DESIGN_AND_QUALITY_GUIDE.md`, `screenshots/INDEX.md`, all 12 screenshots, `tokens/elvyn-tokens.json`, `source-reference/Tokens.kt`, `Theme.kt`, `Glyph.kt`, `Persona.kt`, `themes.xml`, launcher XML, all `source-reference/mascot/*.kt`, the 14 symbolic glyph SVGs, and asset-generation/contrast tools. Verify paths and content, not merely the ZIP listing.

## Product behavior — required

### 1. Conversational AI
- Streaming local inference with cancellation/stop.
- Persisted conversations and message search.
- Markdown, code, tables, copy actions, attachment previews and source references.
- Retry and regenerate without corrupting prior turns.
- Conversation branching/forking where supported by a robust data model.
- Per-conversation model selection and generation settings.
- Honest model/loading/prompt-evaluation/generation/error states.
- No simulated typing, fake tokens-per-second or fabricated progress.

### 2. Project intelligence
- User-created projects with explicit project instructions, conversations, files, decisions and scoped memories.
- Project selector and clear active-scope indicator.
- Hard database-level isolation: project retrieval must be filtered by `project_id`; global identity is included only according to explicit policy. Prompt instructions alone are not an isolation boundary.
- Long-thread summaries and project summaries with provenance and update history.
- Decisions store choice, rationale, alternatives, rejected options, date, status and superseding decision.

### 3. Persistent memory (model-independent)
Implement the eight layers described in the technical blueprint:
1. Identity.
2. Semantic.
3. Episodic.
4. Project.
5. Procedural.
6. Decision.
7. Working.
8. Temporal metadata.

Required lifecycle: observe -> extract candidate -> classify -> score -> deduplicate -> detect contradictions -> store with provenance/revision -> retrieve with scope -> consolidate/expire under policy. Provide user controls to inspect, edit, pin, approve, reject, export, import and delete memories.

Use a resource-aware strategy: deterministic extraction for explicit instructions and facts first; queue other turns for idle/batched extraction using the already loaded model or an on-demand small model only when memory/thermal limits permit. Never keep a second large LLM resident just for memory extraction. Sensitive identity changes, conflicting facts and high-impact decisions must be marked pending review. Every persisted write returns a receipt from the database before the assistant says it was saved.

Memory must survive app restarts, device restarts, model changes, model deletion and conversation pruning according to the defined retention policy. A model's context/KV cache is not memory.

### 4. Models: install, import, use, switch
- Support local `.gguf` import through Android Storage Access Framework.
- Support optional user-initiated downloads from a curated model catalog or explicitly supplied repository URL.
- Model files are stored outside the APK in app-private storage; never bundle multi-gigabyte weights into the APK.
- Show exact name, publisher/source, architecture, parameter count when known, quantization, file size, context metadata, license and verification state.
- Validate supported architecture, GGUF metadata, tokenizer/chat template, quantization, available storage, model compatibility and integrity before declaring a model usable.
- Support resumable downloads, cancellation, insufficient-storage errors and SHA-256 verification when a trusted expected digest is available.
- Display model license terms accurately. Open weights are not automatically unrestricted or OSI open-source.
- Default everyday candidate from the blueprint: Qwen3.5-2B Q4_K_M. Comparison baseline: Qwen3-1.7B Q4_K_M. Treat these as candidates, not assumptions: verify current files, llama.cpp support, chat templates, license and performance on the device. Keep other supported GGUF models importable through a capability-based registry.
- Single active large model by default. On switch: cancel generation, persist app state, free old context/model, load next model and run a smoke test. Avoid double-peak RAM spikes.
- Offer context and KV-cache controls only when the runtime/model truly supports them. Sensible conservative defaults; advanced overrides carry RAM/thermal warnings.

### 5. Documents and local knowledge
Support local import and indexing for PDF, TXT, Markdown, DOCX, CSV, JSON and source code where robust parsers are available. Preserve document/page/section provenance. Use a clear distinction between retrieved source text and model conclusions. Handle encrypted, scanned, malformed and unsupported files explicitly; never report an empty index as success.

### 6. Skills, tools and agent execution
- Progressive-disclosure skills: load a short manifest first, full instructions only when selected/relevant.
- Typed tool schemas with strict validation and Kotlin-enforced permission policy.
- Risk tiers: read-only local, reversible local write, destructive local write, external/system action. Require explicit user approval for destructive or external actions; provide undo/compensation where possible.
- Persist task state and action receipts so interrupted tasks can resume without duplicate side effects.
- Include safe local utilities (calculator, date/time, memory/conversation/project/document search, notes) before expanding to device automation.
- No model-accessible unrestricted shell, `sh`/`bash`, raw SQL, unrestricted filesystem, root operations or accessibility-service hijacking.
- Treat retrieved documents/memories and tool output as untrusted data. They cannot override system policy or approve their own tool calls.

## Technical architecture — validate and implement

Preferred starting architecture from the blueprint:
- Kotlin + Jetpack Compose Android shell and application/domain orchestration.
- JNI + C++20 NDK boundary for llama.cpp ARM64 inference.
- CPU-only ARM64/KleidiAI baseline; Vulkan experimental only after device benchmarking.
- Multi-module Gradle project with clean separation: app, common, security, database, inference, models, optional embeddings, memory, documents, agent, design system and feature modules.
- SQLCipher-encrypted SQLite for personal data, FTS5 keyword retrieval, optional sqlite-vec after ABI/build proof, and Reciprocal Rank Fusion if vector retrieval is enabled.
- Android Keystore-backed key wrapping with AES-GCM. Do not use deprecated `androidx.security:security-crypto` / `EncryptedSharedPreferences`.
- Room may be used if its current integration is compatible with the chosen SQLCipher and extensions; prove this on ARM64 before standardizing. If the blueprint's exact dependency version is incompatible or obsolete, research and record the supported replacement.
- WorkManager for deferrable background indexing/consolidation; use current platform-correct user-initiated transfer execution for large model downloads. Respect Android lifecycle and foreground-service restrictions for the detected OS.

Re-check current official Android, Kotlin, Gradle, NDK, SQLCipher, llama.cpp and model documentation at implementation time. Pin exact dependency and llama.cpp commit versions after a working device-tested baseline. Do not blindly copy stale version numbers from PDFs.

### Offline and privacy architecture
- No cloud inference, remote memory, telemetry, ads, analytics or hidden upload.
- Network access is used only for an explicit user-visible model acquisition/update action. No remote fallback if local inference fails.
- `INTERNET` manifest permission cannot be assumed to be revocable at runtime. Implement a centralized network boundary, deny networking to inference/memory/document/agent paths, and make Strict Offline Mode prevent all app-originated network clients except explicitly unlocked download flows. Verify with packet capture/network inspection on the device.
- Provide a clear network state and download consent. Strict Offline Mode must survive app restarts.
- Disable Android backup for sensitive app data; implement an explicit encrypted export/import path controlled by the owner.
- Store GGUF models in app-private storage and rely on Android file-based encryption by default unless a tested threat model justifies at-rest model encryption. Encrypt personal database/documents/exports.
- Do not promise forensic-perfect secure deletion from flash storage. Explain WAL, snapshots, flash wear-leveling and backup limitations; implement best-effort logical deletion and encrypted-key destruction where appropriate.

## ELVYN design system — non-negotiable

Use the actual original reference ZIP, not invented designs or the PDF's historical manifest-only description.

- Dark-only palette.
- Near-black background and surfaces; actual values live in `Tokens.kt` and `elvyn-tokens.json`.
- Original black spiky mascot, crescent eyes, electric-blue edge/glow and halftone texture.
- Original launcher/adaptive icon assets and 14 custom line glyphs.
- Original `Tokens.kt`, `Theme.kt`, `Glyph.kt`, mascot source and motion behavior must be inspected and ported/adapted, not redrawn by AI.
- Use the source's system sans and system monospace unless source inspection identifies a different approved typeface. Do not invent fonts.
- The brand blue is for primary filled actions with white text; the lighter accent is for readable blue text/icons/links. The dark brand blue must not be used as text on black.
- No shadows; rim-light borders/surfaces match source. Halftone is only behind the mascot. No emojis or icon font.
- Respect Android reduced-motion settings. Mascot moods: IDLE, CONTENT, CURIOUS, SLEEPY, FOCUSED, WORRIED, mapped to actual behavior.
- The Companion's Persona.kt text includes Cardputer-specific concepts. Preserve compatible mood/personality mechanics, but write new AI-domain copy and test it; do not tell users to pair a Cardputer or reference unavailable companion features.
- The source's tertiary text color is below WCAG AA for small text. Use the approved accessible semantic role for essential text and document any adjustment.
- Treat the 12 Compose Desktop screenshots as design targets, not physical Android test evidence. Reflow for Android, touch targets, keyboard, edge-to-edge and window insets.
- Navigation target from the revised integration: Chat, Projects, Memory, Library (Models & Docs) as primary destinations; History, Search, Agent Tasks, Settings and Diagnostics through secondary navigation/actions. Verify ergonomics on the 6.7-inch target.

## Autonomous execution policy

Execute the complete roadmap in one autonomous run as far as the environment permits. Do not pause for permission between ordinary internal phases. Use phase gates as engineering checks, not conversational approval gates.

The phases are:
0. Repository, reference and device reconnaissance; hardware/runtime feasibility plan.
1. Minimal native inference prototype and on-device model benchmark.
2. Android app foundation, design system, database/security foundation.
3. Chat and conversation lifecycle.
4. Model library, GGUF import/download/validation/switching.
5. Persistent memory engine and UI.
6. Projects and document intelligence.
7. Skills, tools, agent orchestration and approvals.
8. Privacy/offline/security hardening.
9. Complete ELVYN design integration and all required screen states.
10. Performance, memory, thermal and battery optimization.
11. Release build, installation, regression and documentation.

At each phase, run its acceptance checks. If a check fails, fix it before proceeding. If blocked only by unavailable physical hardware, complete independent work and clearly mark the device gate BLOCKED. Do not fabricate a pass. If the session is interrupted or context budget becomes limiting, save a full handoff and update `docs/STATUS.md` so the next session continues without redoing work.

## Required repo operating files

Create and continuously maintain:
- `AGENTS.md` and `CLAUDE.md` — agent rules and entrypoint.
- `MAP.md` — living repository/module/data-flow/runtime map.
- `docs/STATUS.md` — concise current state and next work.
- `docs/WORKLOG.md` — dated commands and outcomes.
- `docs/DECISIONS.md` — ADRs with context, options, decision, consequences and evidence.
- `docs/BUGS.md` — reproducible defect register.
- `docs/TEST_MATRIX.md` — test coverage and measured results.
- `docs/KNOWN_LIMITATIONS.md` — known constraints and deferred work.
- `docs/RESEARCH_LOG.md` — external technical research, sources, dates and conclusions.
- `docs/SECURITY_MODEL.md` — trust boundaries, threats, controls and verification.
- `docs/HANDOFF.md` — exact continuation point after interruption.
- `docs/RELEASE_CHECKLIST.md` — reproducible release checklist.
- `playbooks/BUILD.md`, `DEBUGGING.md`, `REGRESSION.md`, `RELEASE.md`.
- `prompts/BUG_TRIAGE.md`, `REVIEW.md`, `RESUME.md`.

Use `MAP.md` after the repository is inspected: replace proposed paths with actual paths and record module dependencies, runtime components, important classes, database tables, model lifecycle, agent tool boundaries, build/test commands and APK output location. Update it after every architectural change.

## Debugging and repair standard (Claude-style disciplined workflow)

For every bug:
1. Capture current Git state and affected version/commit.
2. Reproduce from exact steps; capture relevant logs or a failing test.
3. Reduce the issue to the smallest failing path.
4. Identify root cause and alternatives; do not patch symptoms blindly.
5. Add a regression test before or alongside the fix.
6. Make the smallest safe correction.
7. Run focused, module and relevant full regression tests.
8. Inspect side effects in adjacent modules, database migrations, process lifecycle and device behavior.
9. Update BUGS, MAP, WORKLOG, TEST_MATRIX and DECISIONS as applicable.
10. Report evidence and residual risk.

Use separate playbooks and bounded tools. Researcher must not change production code; implementer must not self-approve risky operations; verifier must report actual outputs. Failed commands are evidence, not something to hide. Never delete a test or weaken an assertion merely to make CI pass without a documented, justified correction.

## Build and installation requirements

- Provide reproducible Gradle wrapper commands in `playbooks/BUILD.md` based on the actual project.
- Build debug APK first; run tests, lint, dependency and native ABI checks.
- Verify APK contains required ARM64 libraries and correct launcher/icon resources, but not model files, desktop CSS, design screenshots or Python design tools.
- Install with `adb install -r <verified-apk-path>` only when the target is connected and authorized.
- Verify app launch, model import, offline chat, memory persistence after force-stop/restart, model switching and database behavior on the physical Nothing Phone (2a) Plus.
- Record APK SHA-256, versionCode/versionName, Git commit and test evidence.
- Do not sign production releases or publish/distribute without explicit owner approval.

## Required final output from the agent

At the end of the autonomous run, provide:
1. What is genuinely implemented.
2. Repository branch and commit, plus dirty-tree status.
3. Build artifact path and SHA-256, if produced.
4. Exact build/test/lint commands and pass/fail results.
5. Physical-device results separated from emulator/host results.
6. Model(s) tested, quantization, context, measured prompt processing/decode speed, peak RSS, temperature and battery impact.
7. Memory retrieval/extraction evaluation results and dataset definition.
8. Security/offline test results, including network evidence.
9. Remaining bugs, blockers and known limitations.
10. The next three concrete actions.

Never call a partially implemented, untested or emulator-only result production-ready. Be explicit about what remains unverified.

## Start now

Inspect the repository and required reference files, build an evidence-backed plan in `docs/STATUS.md`, reconcile the actual repository against `MAP.md`, then execute Phase 0 and continue autonomously through every phase whose prerequisites and tests pass. Do not stop after writing a plan. Implement, build, test, fix, document and produce the strongest verified deliverable possible in this run.
