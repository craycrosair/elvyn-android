# Next Work

In order. Each item says what must be true to call it done. Finding details are in [CODE_AUDIT_MATRIX](CODE_AUDIT_MATRIX.md).

## 1. Nothing Phone (2a) Plus

The emulator self-test in CI covers first start, documents, backups, chat, Stop, regenerate, restart, factory reset and the SQLCipher tests. Only a phone can show the rest. Use a test install with no real data.

1. **Upgrade:** install the new version over the old one. Done when every chat, project and memory is still there (schema version 7).
2. **Processor:** Settings shows `KleidiAI=true`. With each mode's model loaded, run **Settings → Speed Check** twice, once cool and once after ten minutes of replies, and copy the results: they show the old way next to every choice of cores.
3. **Small phone (T-058):** on a phone with 4 GB, the introduction recommends a model that then loads, and each mode answers with its smaller model.
4. **Work modes (T-033, T-034):** download the three models and send a message in each mode.
5. **Forget (ADR-018)** and a document that contains `<|im_end|>` (AUD-003).
6. **Leaving during a reply (T-059):** ask for a long reply, lock the phone. Done when the notification says that the reply is ready and the whole text is in the chat.
7. **Downloads (T-057):** start one, open other apps, lock the phone for ten minutes, swipe Coco Pocket AI away. Done when it finishes and the notification showed it.
8. **Photos (T-061):** in Everyday mode add a photo, agree to the download, then ask about a printed page and about a photo of a thing. Note how long each takes and whether the phone gets hot. Lock and open the app: the photos are still in the chat.
9. **Voice (T-062):** is there a microphone button beside an empty message field? Speak a message in flight mode, in English and in Malayalam or Hindi. Turn on Settings > Read replies aloud and ask something: the voice starts before the reply ends.
10. **Share and lock (T-063):** select text in the browser and choose Ask Coco; share a photo and a PDF. Turn on Settings > Lock Coco Pocket AI, leave for two minutes and come back: nothing of the chat shows before the fingerprint. With TalkBack on, send a message: the reply is spoken.
11. **Old chats (T-064):** have a long chat, answer in another one, go back and ask again: the reply starts about as fast as in a chat that is open. Do the same after swiping the app away. Search for a Hindi or Malayalam word from a chat.
12. **Look and feel:** keyboard, system bars, file picker, rotation, a long reply, Back on every screen.
13. **Keys (AUD-005):** reboot and open the app again.
14. **Factory reset (AUD-015)** while idle, while a reply is written and while a model downloads. Done when nothing is left and onboarding returns.
15. **Words and languages (T-070, T-071):** look through every screen for a text that is cut off. Choose Malayalam, then Hindi, for this app in Android's settings, and let somebody who grew up with each language read them.
16. **Long replies and questions (T-075):** ask for a story of 3,000 words in Everyday and let it finish. Paste a text of many pages with a question about its middle. Go on with one chat for thirty messages, then ask about its beginning. Note the time, the heat and whether Android closes the app. Settings shows both limits empty.
17. **Pictures (T-077):** get the picture maker in Settings. Ask for five pictures one after another with Everyday loaded, and note the time of each, the heat and whether Android closes the app. Stop one, lock the phone during one, share one and save one. Ask for one in Malayalam.

## 2. Offline packet capture

Capture traffic with Strict Offline on during chat, import, memory and tool use. Done when the app sends nothing. Then confirm a download contacts only expected hosts.

## 3. Performance

`scripts/benchmark_device.sh`, load time, first token, tokens per second, memory, heat, and a two-hour soak. Record measured numbers only. Needs item 1.

## 4. Release warnings

Review the 25 lint warnings, decide on dependency updates, run a dependency vulnerability scan.

## 5. Release readiness

**Owner approval required:** project licence, signing key and its storage, distribution channel, and the release itself. Do not start without it.

## Later

Low findings, model-initiated tool calls, scheduled memory extraction (LIM-009), vector search (LIM-004), Vulkan (LIM-003).
