# Next Work

In order. Each item says what must be true to call it done. Finding details are in [CODE_AUDIT_MATRIX](CODE_AUDIT_MATRIX.md).

## 1. Decide two findings (owner)

- **AUD-014:** what a search outside any project should find.
- **AUD-018:** what happens to a project's chats when the project is deleted.

## 2. Nothing Phone (2a) Plus

The emulator self-test in CI covers first start, documents, backups, chat, Stop, regenerate, restart, factory reset and the SQLCipher tests. Only a phone can show the rest. Use a test install with no real data.

1. **Upgrade:** install the new version over the old one. Done when every chat, project and memory is still there (schema version 3).
2. **Processor:** Settings shows `KleidiAI=true`. With each mode's model loaded, run **Settings → Speed Check** twice, once cool and once after ten minutes of replies, and copy the results: they show the old way next to every choice of cores.
3. **Work modes (T-033, T-034):** download the three models and send a message in each mode.
4. **Forget (ADR-018)** and a document that contains `<|im_end|>` (AUD-003).
5. **Look and feel:** keyboard, system bars, file picker, rotation, a long reply, Back on every screen.
6. **Keys (AUD-005):** reboot and open the app again.
7. **Factory reset (AUD-015)** while idle, while a reply is written and while a model downloads. Done when nothing is left and onboarding returns.

## 3. Offline packet capture

Capture traffic with Strict Offline on during chat, import, memory and tool use. Done when the app sends nothing. Then confirm a download contacts only expected hosts.

## 4. Performance

`scripts/benchmark_device.sh`, load time, first token, tokens per second, memory, heat, and a two-hour soak. Record measured numbers only. Needs item 2.

## 5. Release warnings

Review the 25 lint warnings, decide on dependency updates, run a dependency vulnerability scan.

## 6. Release readiness

**Owner approval required:** project licence, signing key and its storage, distribution channel, and the release itself. Do not start without it.

## Later

Low findings, model-initiated tool calls, scheduled memory extraction (LIM-009), vector search (LIM-004), Vulkan (LIM-003).
