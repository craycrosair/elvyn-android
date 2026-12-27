# Native Inference

Source: `core/inference/src/main/cpp/elvyn_llama.cpp`, `CMakeLists.txt`, and `LlamaCppEngine.kt` (bridge, engine and `InferenceCoordinator`).

## Runtime

- llama.cpp `v1.2.0`, commit `7b923e60af99239b876f33c192b736623ab573cf`. The pin is `third_party/llama.cpp.pin`; run `scripts/bootstrap_native.sh` to fetch and verify it. CMake stops with an error if the checkout is missing.
- CPU only. `arm64-v8a` uses NEON and KleidiAI. `x86_64` is limited to SSE4.2 so it runs on emulators without AVX. Vulkan and OpenMP are off.
- KleidiAI source is downloaded by CMake on the first arm64 build, unless `third_party/kleidiai` exists.
- Libraries use 16 KB page alignment.

## Boundary

`LlamaNativeBridge` declares 15 native methods: init, shutdown, load, unload, is-loaded, inspect, two generate calls, cancel, last error, metrics, current and peak RSS, topology, and system info. Native state is one process-wide object behind a mutex. No native pointer is exposed to Kotlin.

Strings cross JNI as UTF-16 with explicit conversion, because JNI's modified UTF-8 breaks on emoji. Tokens are buffered until they form complete UTF-8.

Native status codes: 0 ok, 1 not loaded, 2 load failed, 3 context failed, 4 prompt overflow, 5 cancelled, 6 decode failed, 7 invalid argument, 8 max tokens, 9 context limit, 10 corrupt output, 11 timeout.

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
- Generation **blocks** that thread. Only the producer may run on it; the collector must run elsewhere. Putting `flowOn(dispatcher)` around the collector caused AUD-001, where long replies hung. `BlockingProducerStreamTest` guards this, so keep its fake engine blocking.
- `cancelGeneration()` sets an atomic flag that both the decode loop and llama.cpp's abort callback check. It works from any thread. Known gaps: AUD-008.
- The load-time smoke test does collect on the native thread. It is safe only because it asks for 8 tokens, below the 64-event buffer. Do not raise that number without changing the structure.

## Generation

Prompts use the model's own chat template through Jinja. The longest token prefix shared with the previous prompt is kept in the KV cache. `PerformanceProfile` sets thread cap, batch sizes, automatic context limit and KV quantisation (Q8 with F16 fallback). `ThinkingTagParser` separates `<think>` text, and `StopSequenceFilter` handles stop strings split across tokens.

## Open issues

AUD-003 (control-token injection), AUD-007 (invalid UTF-8), AUD-008 (lost cancel), AUD-009 (overflow shown as an empty reply), AUD-021 (JNI robustness). See [CODE_AUDIT_MATRIX](CODE_AUDIT_MATRIX.md).

## Upgrading llama.cpp

Change the pin and ADR-002 together, delete the local checkout yourself, run the bootstrap script, rebuild both ABIs, check the 15 exports and 16 KB alignment, then test a real model on a device.
