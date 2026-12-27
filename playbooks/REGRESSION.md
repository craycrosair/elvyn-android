# Regression Review Playbook

Review every change in these dimensions:

- Functional behavior and user-visible states.
- Existing APIs and data/schema compatibility.
- Model loading/unloading, cancellation and concurrent requests.
- Memory provenance, revisions, retrieval quality and project isolation.
- Native memory lifetime, JNI ownership, ABI and crash recovery.
- Agent tool authorization, idempotency, approval state and undo.
- Offline network boundary and privacy leakage.
- App lifecycle, process death, low-memory, thermal and battery.
- Original ELVYN visual system, accessibility and reduced motion.
- Build size, APK contents and license disclosures.

Require tests proportionate to risk. Security, data migration, native memory and project isolation changes require focused tests and independent reviewer scrutiny. Record unresolved regression risk rather than marking it as passed.
