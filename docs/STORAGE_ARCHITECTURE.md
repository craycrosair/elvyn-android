# Storage Architecture

Defined in `ElvynStorageLayout.kt`. Everything is app-private.

```
<files>/elvyn/
  models/installed/    verified GGUF files
  models/downloads/    partial downloads
  models/quarantine/   files that failed checks
  database/ configuration/ memory/ documents/ cache/ logs/ temporary/ backups/
<databases>/elvyn_encrypted.db   plus -wal and -shm
<shared_prefs>/elvyn_keystore_envelope.xml   wrapped database key
```

Several `elvyn/` folders are reserved and created but not used by a feature yet: documents and memories live in the database.

- **Legacy migration:** files from `files/models` and `files/models_quarantine` are moved, not deleted, and database paths are updated.
- **Path safety:** model deletion checks the canonical path against the owned roots.
- **Outside the app folder:** only files the user picks or creates through the system file picker.
- **Factory reset:** wipes owned folders, database, preferences and key, then scans for leftovers and reports them. Files the user imported from or exported to elsewhere are not touched.
- **Uninstall:** Android removes all of it.

Open issues: AUD-015, AUD-023.
