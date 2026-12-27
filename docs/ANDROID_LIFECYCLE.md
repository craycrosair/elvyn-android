# Android Lifecycle

- **Start:** `ElvynApplication.onCreate` does no heavy work. `ElvynContainer` is built on `Dispatchers.IO` and published as `Initializing`, `Ready` or `Failed`; the UI draws immediately and offers a retry on failure. The native library loads lazily.
- **Foreground and background:** tracked by a synchronised set of started activities. Going to the background changes the state from `READY_RESIDENT` to `BACKGROUND_RESIDENT` and unloads nothing.
- **Memory pressure:** `onTrimMemory` only records the level (ADR-010). Android may kill the process.
- **Process death:** the next launch compares the stored residency record's process UUID with its own and reports `EVICTED_BY_SYSTEM`. Messages left as `STREAMING` are recovered with the text saved at the last checkpoint.
- **Generation:** owned by the process-scoped `GenerationSessionController`, so rotation or closing the Activity does not stop it. There is no foreground service, so Android may stop it in the background.
- **Unload & Exit:** waits for generation to finish, unloads, checkpoints the WAL and finishes the task. The app never kills its own process.
- **Factory reset:** cancels and waits, unloads, closes the database, wipes storage, destroys the key and builds a new container.

None of these paths has been verified on the target phone. Some were run on an x86_64 emulator on 2026-12-26, before later changes.

Open issues: AUD-008, AUD-011, AUD-015, AUD-016.
