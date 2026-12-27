# ELVYN Required Source Inputs (Audit on 2026-12-26)

| Required input | Status | Verified path / evidence | Action needed |
|---|---|---|---|
| `elvyn-design-reference-pack` | PRESENT & INTEGRATED | `design-reference/elvyn-design-reference-pack/` (61 files, 10 dirs, tracked in Git). Ported into `:core:designsystem` and `:app` launcher resources. | Device visual parity check pending phone connection |
| `AGY_START_HERE.md` | MISSING | Absent from workspace | Owner to provide if it contains additional rules beyond `MASTER_PROMPT.md` |
| `ELVYN Local Android AI Blueprint.pdf` | MISSING | Absent from workspace | Owner to supply if additional blueprint details beyond `docs/*` are needed |
| `ELVYN Design Reference Integration.pdf` | MISSING | Absent from workspace | Owner to supply if needed |
| `AGENTS.md`, `CLAUDE.md`, `MASTER_PROMPT.md`, `docs/*`, `playbooks/*`, `prompts/*` | PRESENT | Inspected directly inside workspace | Maintained continuously |
| `third_party/llama.cpp` | PINNED | Cloned tag `v1.2.0` (`7b923e60af99239b876f33c192b736623ab573cf`); gitignored, recorded in `third_party/llama.cpp.pin` | Run `scripts/bootstrap_native.sh` |
