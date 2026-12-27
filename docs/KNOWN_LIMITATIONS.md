# ELVYN Known Limitations and Deferred Work

| ID | Limitation | Impact | Workaround | Revisit when | Evidence / status |
|---|---|---|---|---|---|
| LIM-001 | Physical-device inference performance is not yet measured | Model selection and context defaults remain provisional | Run Phase 1 benchmark on Nothing Phone (2a) Plus | Device connected | BLOCKED (no ADB device) |
| LIM-002 | MediaTek NPU access is not assumed | CPU ARM64/KleidiAI is default backend | CPU ARM64 | Public SDK supports MT6886c | Design constraint |
| LIM-003 | Mali-G610 Vulkan disabled by default | No GPU acceleration | CPU ARM64 | Physical benchmark proves benefit | Design constraint |
| LIM-004 | Optional `sqlite-vec` vector search deferred | FTS5 keyword retrieval only in v0.1 | Porter unicode61 FTS5 + importance/pinned scoring | ARM64 + SQLCipher ABI/recall proven | Deferred |
| LIM-005 | Android `INTERNET` manifest permission cannot be revoked dynamically | Network isolation relies on centralized `OfflineNetworkGate` | Only `ModelStorageManager` receives network gate; cleartext disabled | Packet-capture verification on phone | Design constraint |
| LIM-006 | NAND flash wear-leveling prevents forensic secure wipe claims | Best-effort logical deletion + `secure_delete` + Keystore key destruction only | Encrypted DB + explicit disclaimer | Security review | Platform constraint |
| LIM-007 | Reference PDFs (`ELVYN Local Android AI Blueprint.pdf`, `ELVYN Design Reference Integration.pdf`) and `AGY_START_HERE.md` are missing from disk | PDF-only nuances not in repo markdown cannot be cross-checked (`elvyn-design-reference-pack` IS now present and integrated) | Rely on `AGENTS.md`, `MASTER_PROMPT.md`, `docs/*`, and `design-reference/elvyn-design-reference-pack/` | Owner supplies PDFs | Partial (design ZIP resolved) |
| LIM-008 | Scanned/image-only PDFs have no bundled OCR engine | Returns explicit `SCANNED_NO_TEXT` status instead of empty index | User supplies text-layer PDF or TXT/MD | Optional local OCR scoped | Explicit v0.1 limit |
| LIM-009 | Tier 1 idle-batch LLM memory extraction interface implemented, not yet scheduled via WorkManager | Automatic capture uses Tier 0 deterministic extraction only in v0.1 | Explicit `Remember` / `I prefer` / `We decided` / manual Add + review | On-device thermal/battery profiling | Deferred |
| LIM-010 | Release APK (`app-arm64-v8a-release-unsigned.apk`) is unsigned | Cannot install release APK on Android without signing | Install `app-arm64-v8a-debug.apk` for testing; sign release only with owner approval | Owner approval for signing | Governance gate |
| LIM-011 | The model cannot propose or run tools; tools run from UI actions only | Agent features are user-driven | Use the Agent screen | After AUD-013 is fixed | By design today |
| LIM-012 | Forgetting a memory does not remove the same text from chats, agent receipts or exported backups | The model can still read it in the same chat, and importing an old backup restores it. "Forget that", with nothing named, does nothing | Delete the chat; export a new backup | Owner asks for it | Accepted by the owner with ADR-018 |
| LIM-014 | Work modes are untested on the phone, and a 4B model may write only a few tokens a second there (estimate) | Slow replies; a mode change also waits for the model to load | Assign a smaller installed model to the mode in Library | Speed measured on the phone | Open |
| LIM-013 | No in-app licence attribution (AUD-019) | Blocks distribution | None | Before any release | Open |
