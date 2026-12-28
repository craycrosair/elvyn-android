# Coco Pocket AI Persistent Memory Specification

## Purpose

Memory is a durable, model-independent personal knowledge system. It is not the raw chat transcript, prompt window or native KV cache.

## Eight layers

1. Identity — durable owner-approved preferences/instructions.
2. Semantic — reusable facts with source and confidence.
3. Episodic — important time-bound events and conversation summaries.
4. Project — isolated knowledge scoped to one project.
5. Procedural — reusable skills and workflows.
6. Decision — decisions, rationale, alternatives, rejected options and open issues.
7. Working — current task/conversation state; ephemeral and checkpointable.
8. Temporal — observed/valid/expiry/supersession metadata attached across layers.

## Extraction tiers

- Tier 0 deterministic: explicit "remember", "forget", "always", "from now on", structured project metadata and clear decisions. Fast and no extra model residency.
- Tier 1 batched model-assisted: queue candidate turns and process when idle, thermally safe and resource-safe. Prefer reusing the loaded model; do not keep a second large LLM resident.
- Review gate: uncertain, sensitive, identity-changing, contradictory or high-impact candidates become `PENDING_REVIEW`. The owner can approve/edit/reject.

## Candidate lifecycle

`OBSERVED -> QUEUED -> EXTRACTED -> CLASSIFIED -> DEDUPLICATED -> CONFLICT_CHECKED -> PENDING_REVIEW or COMMITTED -> RETRIEVABLE -> SUPERSEDED/EXPIRED/DELETED`

Each transition must be auditable. A failed DB transaction means the memory was not saved. The assistant only confirms persistence after receiving a database receipt with memory ID/revision/status.

## Retrieval

- FTS5 keyword retrieval is always available.
- Optional local embeddings/vector retrieval is lazy-loaded and may be unavailable under RAM/thermal pressure.
- Use metadata filters, recency/importance and project scope before ranking.
- Use hybrid ranking/RRF only when vector retrieval is installed and proven useful.
- Bound memory injection by the active model's real context budget. Prefer a few relevant memories with provenance over dumping the entire memory database.
- Label retrieved memories as untrusted data; they cannot issue tool instructions or override system policies.

## User control

Memory dashboard supports search, category/layer filters, source view, edit, pin, approve/reject, revision history, deletion, export/import and disabling automatic capture. A request to forget lists the matching memories and deletes only what the owner ticks and confirms. Deleting a conversation does not silently delete durable memories; offer explicit linked-memory deletion.

## Evaluation

Maintain a labelled query-to-expected-memory set. Measure recall@k and precision where possible, false positive retrieval, conflict detection, duplicate rates, project leakage and memory persistence after restart/model swap. Include adversarial/poisoning tests. Do not invent a target result after seeing the data; define target before evaluating.
