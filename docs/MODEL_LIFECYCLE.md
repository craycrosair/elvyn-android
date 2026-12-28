# Model Lifecycle

```mermaid
flowchart LR
  A["Catalog or custom URL"] -->|"consent token"| D["downloads/*.part"]
  B["File picker"] --> P0["quarantine/*.part"] --> P
  D -->|"SHA-256 when known"| P["GGUF header parse"]
  P -->|ok| I["installed/"]
  P -->|bad| Q["quarantine/"]
  I --> L["load"] --> S["smoke test, 8 tokens"] -->|ok| R["resident"]
  S -->|fail| U["unloaded"]
```

- **Catalog:** 18 GGUF entries in `ModelCatalog.kt` with size, SHA-256 and licence note. No weights are in the repository or the APK. Licences differ: Apache-2.0, Llama 3.2 Community, and Gemma terms.
- **Download:** `ModelStorageManager` over HTTPS through `OfflineNetworkGate`. Downloads resume with `Range`. Most catalog URLs point at a mutable branch, so the digest is what protects integrity. The mode models are pinned to a revision as well.
- **Import:** the chosen file is copied into app-private storage and hashed. The original is untouched.
- **Verification states:** `VERIFIED_HASH` means the file matches. `VERIFIED_HASH_AND_LOAD` and `VERIFIED_LOAD_ONLY` mean it also loaded and produced tokens on this device. Only a real load may set the last two.
- **Parsing:** `GgufMetadataParser` reads untrusted input. It limits string length, array size, key count and array nesting (8 levels).
- **Switching:** cancel, unload, load, smoke test. Two models are never resident together.
- **Work modes:** `WorkModes.kt` gives Everyday, Coding and Pentest a default model, a smaller one where the phone cannot load it (ADR-032), instructions and limits (ADR-019). The mode is saved in the chat's generation settings, so no migration was needed, and chats without one use whichever model is loaded, as before. When a message is sent, the app loads the mode's model first if another one is resident. If the model is not installed, nothing is sent: the app offers the download and keeps the draft. The user can assign any installed model to a mode in Library.
- **Residency:** the model stays loaded in the background, and trim callbacks are only recorded (ADR-010). A stored record with a per-process UUID lets the next launch detect that Android killed the process (`EVICTED_BY_SYSTEM`).

Open issues: AUD-020, AUD-023, AUD-031.
