# Next Work

In order. Each item says what must be true to call it done. Finding details are in [CODE_AUDIT_MATRIX](CODE_AUDIT_MATRIX.md).

## 1. Run on a device or emulator

Everything below depends on this. Use a test install with no real data.

1. **SQLCipher migration tests.** `./gradlew :core:database:connectedDebugAndroidTest`. Done when all 7 tests pass.
2. **Streaming check for AUD-001.** Load a small model and ask for a reply of 500 or more tokens. Done when text appears live, the reply finishes, and Stop works mid-reply.
3. **Key storage check for AUD-005.** Fresh install, add a chat, force-stop, reopen, reboot, reopen. Done when the data is still there.
4. **Work modes (T-033, T-034).** Download the three models, send a message in each mode, and check that the right model loads and answers, that a missing model offers its download, and that old chats still open and reply.
5. **Lifecycle.** Rotation, background, process kill during a reply, evict and restore, Unload & Exit.

## 2. Fix the high-severity findings (no device needed)

1. **AUD-002 Forget.** Fixed on host (ADR-018). Still to do on a device: check the Forget card on the Memory screen, confirm and cancel a request, and upgrade an install that has a wrongly saved entry.
2. **AUD-003 Control-token injection.** Fixed on host. Still to do on a device: load a real model, import a document containing `<|im_end|>`, and check that a question about it is answered normally.

## 3. Fix medium findings that lose data or mislead

Suggested order: AUD-017 export, AUD-009 empty reply, AUD-010 regenerate, AUD-011 double send, AUD-012 large imports, AUD-013 approval scope, AUD-016 Back button, AUD-008 cancel, AUD-007 UTF-8. **AUD-014 and AUD-018 need an owner decision** on what Global scope should include and what deleting a project should do.

## 4. Nothing Phone (2a) Plus

Install the arm64 build, check keyboard, insets, file picker, downloads and the instrumented tests. Needs item 1.

## 5. Factory reset (AUD-015)

On a disposable profile: reset while idle, while generating and while downloading. Done when nothing is left, onboarding returns, and files outside the app are untouched.

## 6. Offline packet capture

Capture traffic with Strict Offline on during chat, import, memory and tool use. Done when the app sends nothing. Then confirm a download contacts only expected hosts.

## 7. Performance

`scripts/benchmark_device.sh`, load time, first token, tokens per second, memory, heat, and a two-hour soak. Record measured numbers only. Needs items 1 and 4.

## 8. Release warnings and attribution

Review the 25 lint warnings, decide on dependency updates, add licence attribution (AUD-019), run a dependency vulnerability scan.

## 9. Release readiness

**Owner approval required:** project licence, signing key and its storage, distribution channel, and the release itself. Do not start without it.

## Later

Low findings, model-initiated tool calls, scheduled memory extraction (LIM-009), vector search (LIM-004), Vulkan (LIM-003).
