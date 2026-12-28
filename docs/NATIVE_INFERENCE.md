# Native Inference

Source: `core/inference/src/main/cpp/elvyn_llama.cpp` (JNI, loading, decoding), `elvyn_prompt.cpp` (messages to tokens, no JNI), `elvyn_prompt_cache.cpp` (what the model has already read, no JNI), `elvyn_sampler.cpp` (picks the next token, no JNI), `elvyn_cores.cpp` (runs the model on kept threads, no JNI), `elvyn_speed_tuner.cpp` (decides which cores, no llama.cpp), `elvyn_cpu.cpp` (picks the maths for the processor, no JNI), `CMakeLists.txt`, and `LlamaCppEngine.kt` (bridge, engine and `InferenceCoordinator`).

## Runtime

- llama.cpp `v1.2.0`, commit `7b923e60af99239b876f33c192b736623ab573cf`. The pin is `third_party/llama.cpp.pin`; run `scripts/bootstrap_native.sh` to fetch and verify it. CMake stops with an error if the checkout is missing.
- CPU only. `arm64-v8a` has two copies of ggml's processor code: one for every 64-bit phone inside `libelvyn_llama.so`, and one for ARMv8.2 with dot product and half precision, with KleidiAI, in `libelvyn_fast.so` (ADR-024). `use_fast_cpu` swaps the second in before the first model loads, if the processor has the instructions. `x86_64` is limited to SSE4.2 so it runs on emulators without AVX. Vulkan and OpenMP are off.
- KleidiAI source is downloaded by CMake on the first arm64 build, unless `third_party/kleidiai` exists.
- `libelvyn_llama.so` exports only what `exports.map` lists: the JNI functions and what the fast library needs. After a llama.cpp update the linker names any symbol that is missing there.
- Link-time optimisation is on, except for ggml. llama.cpp's `common` part is built for size (ADR-023).
- Libraries use 16 KB page alignment.

## Boundary

`LlamaNativeBridge` declares 14 native methods: init, shutdown, load, unload, is-loaded, inspect, generate, stop, last error, metrics, current and peak RSS, topology, and system info. Native state is one process-wide object behind a mutex. No native pointer is exposed to Kotlin.

Strings cross JNI as UTF-16 with explicit conversion, because JNI's modified UTF-8 breaks on emoji. Tokens are buffered until they form complete UTF-8, and bytes that never can become U+FFFD (`elvyn_reply.h`).

Native status codes: 0 ok, 1 not loaded, 2 load failed, 3 context failed, 4 prompt overflow, 5 cancelled, 6 decode failed, 7 invalid argument, 8 max tokens, 9 context limit, 11 timeout (10 is no longer used).

## Threading: read before changing

```mermaid
sequenceDiagram
  participant UI as Collector (caller's context)
  participant Ch as Channel (64)
  participant N as elvyn-native-inference thread
  UI->>N: collect source().flowOn(dispatcher)
  N->>N: nativeGenerateMessages() blocks for the whole reply
  loop each token
    N->>Ch: trySendBlocking(token)
    Ch->>UI: event
  end
  N-->>UI: Completed / Cancelled / Failed
```

- There is one native thread. A coroutine `Mutex` allows one generation at a time.
- Generation **blocks** that thread. Only the producer may run on it; the collector must run elsewhere. Putting `flowOn(dispatcher)` around the collector caused AUD-001, where long replies hung. The engine must hand out `nativeReplyStream` itself: a `flow { emitAll(…) }` around it is collected on the blocked thread too and brings the hang back. `BlockingProducerStreamTest` runs the engine's own stream, so keep its fake native part blocking.
- Every reply gets a number when its stream is created. `cancelGeneration()` stops all numbers given out so far, so it also reaches a reply that has not started, and never a later one. The decode loop and llama.cpp's abort callback check it. It works from any thread. Cancelling the collecting coroutine stops that one reply.
- Inside a reply that thread works together with a pool of threads from `CoreRunner`, and may be moved to the fast cores for that time. `CoreRunner::Session` puts it back and lets the pool sleep. Every `llama_process` call of the app goes through `CoreRunner::process`.
- The load-time smoke test does collect on the native thread. It is safe only because it asks for 8 tokens, below the 64-event buffer. Do not raise that number without changing the structure.

## Generation

Prompts use the model's own chat template through Jinja, then llama.cpp's built-in templates, then ChatML.

**Control tokens come only from the template.** `render_prompt` returns the prompt in parts, each marked as template text or message text. `tokenize_prompt` recognises control tokens in template text only, so `<|im_end|>` in a document stays ordinary text (AUD-003). Never join the parts before tokenising. This covers tokens the model file marks as control; llama.cpp always recognises tokens marked as user-defined.

**Only new text is read.** `PromptCache` keeps the longest beginning the new prompt shares with the last one. Most models can drop the rest. Models with recurrent layers (Qwen3.5) cannot, so two snapshots of their recurrent state are taken while a prompt is read: where the newest message starts, and just before the reply. The newest one inside the shared beginning is put back. If that fails, the whole prompt is read, as before (BUG-042).

This only helps while the beginning stays the same. `ContextAssembler` therefore puts whatever is chosen for one message (skills, retrieved memories, document excerpts) in that message, not in the system prompt, and `ChatWindow` cuts a chat rarely, by its older half (ADR-049). Do not put anything that changes per message into the system prompt.

**A reply can go on.** When the last message of a prompt is the assistant's own, its text stands behind the opening of the reply and the model writes on from there (`take_begun_reply`). The controller uses this when a reply fills the context, and for the Continue button.

**The next message gets a head start.** A finished reply still has to be read in the form the template gives it in a history, and after a long reply that was most of the wait before the next answer. `InferenceCoordinator.readAhead` now does it right after the reply, up to where the next message will begin (ADR-025). It is a `nativeGenerateMessages` call without a callback: no answer, no events, no change to the metrics of the last reply. It holds the same mutex as a reply, and everything that stops a reply stops it.

A Stop or a timeout keeps what was read (`set_interrupted`). The token that was being worked on may be half written, so the next prompt always drops it or goes back to a snapshot. Only an error clears everything.

`SpeedTuner` finds the fastest cores up to the profile's thread cap, and `ElvynApplication` passes on Android's thermal status (ADR-027). `PerformanceProfile` sets thread cap, batch sizes, automatic context limit and KV quantisation (Q8 with F16 fallback). `ThinkingTagParser` separates `<think>` text, and `StopSequenceFilter` handles stop strings split across tokens.

## Open issues

AUD-007, 008, 009 and 021 are fixed and need a device run. See [CODE_AUDIT_MATRIX](CODE_AUDIT_MATRIX.md).

## Host test

`scripts/native_host_tests.sh` builds `elvyn_prompt.cpp`, `elvyn_prompt_cache.cpp`, `elvyn_cpu.cpp` and the fast maths library for the computer. CI runs it on x86 and on ARM. The first is checked with real vocabularies and templates from the llama.cpp checkout, the second with tiny random models of a plain and a Qwen3.5 type. It needs no Android SDK or model weights.

`scripts/check_mode_models.sh` does the same with the real mode models, including a second question. It downloads about 7.6 GB. CI runs it on an ARM computer, so it uses the same maths as a phone.

## Upgrading llama.cpp

Change the pin and ADR-002 together, delete the local checkout yourself, run the bootstrap script and the host test, rebuild both ABIs, check the 15 exports and 16 KB alignment, then test a real model on a device.
