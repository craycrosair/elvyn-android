# Android Lifecycle

- **Start:** `ElvynApplication.onCreate` does no heavy work. `ElvynContainer` is built on `Dispatchers.IO` and published as `Initializing`, `Ready` or `Failed`; the UI draws immediately and offers a retry on failure. The native library loads lazily.
- **Foreground and background:** tracked by a synchronised set of started activities. Going to the background changes the state from `READY_RESIDENT` to `BACKGROUND_RESIDENT` and unloads nothing.
- **Memory pressure:** `onTrimMemory` only records the level (ADR-010). Android may kill the process.
- **Process death:** the next launch compares the stored residency record's process UUID with its own and reports `EVICTED_BY_SYSTEM`. Messages left as `STREAMING` are recovered with the text saved at the last checkpoint.
- **Generation:** owned by the process-scoped `GenerationSessionController`, so rotation or closing the Activity does not stop it. When the app leaves the screen while a message is prepared or answered, `ReplyService` keeps it working until the reply ends (ADR-033). Opening the app ends the service. A notification says that the reply is ready, without its text. The screen stays on while a reply is written.
- **Model transfers:** owned by the process-scoped `ModelTransfers`, kept going by a user-initiated job (Android 14 and later) or a foreground service (older versions, and imports). A download is stored until it is finished or cancelled and continues after process death. See ADR-031.
- **Unload & Exit:** waits for generation to finish, unloads, checkpoints the WAL and finishes the task. The app never kills its own process.
- **Factory reset:** cancels and waits, unloads, closes the database, wipes storage, destroys the key and builds a new container.

None of these paths has been verified on the target phone. Some were run on an x86_64 emulator on 2026-12-26, before later changes.

The transfer paths run on emulators with Android 9, 13, 14 and 16 in CI (T-057).
