# ELVYN Technical Research Log

### R-20261226-01 — llama.cpp latest release & Android KleidiAI build
- **Date checked:** 2026-12-26
- **Official sources:** GitHub API `https://api.github.com/repos/ggml-org/llama.cpp/releases/latest`, `docs/android.md`, `examples/llama.android/lib/src/main/cpp/`, `ggml/src/ggml-cpu/CMakeLists.txt` at tag `v1.2.0`
- **Finding:** Latest release is `v1.2.0` (`2026-12-16T10:52:54Z`), commit `7b923e60af99239b876f33c192b736623ab573cf`. API uses `llama_process(ctx, LLAMA_PROCESS_TYPE_DECODE, batch.get())`, `llama_memory_clear(llama_get_memory(ctx), false)`, `common_chat_templates_init`, and `GGML_CPU_KLEIDIAI=ON` (fetches Arm KleidiAI `v1.32.0`, MD5 `05f1953428ffe8e8c7f585dc6d508887`).
- **Confidence:** High (verified directly against cloned `v1.2.0` headers and CMake files).
- **Decision impact:** ADR-002 / ADR-003 accepted provisionally pending on-device benchmark.

### R-20261226-02 — SQLCipher Android & 16 KB page alignment
- **Date checked:** 2026-12-26
- **Official sources:** Maven Central `https://repo1.maven.org/maven2/net/zetetic/sqlcipher-android/4.22.0/sqlcipher-android-4.22.0.pom`
- **Finding:** Current artifact is `net.zetetic:sqlcipher-android:4.22.0` (depends on `kotlin-stdlib:2.2.10` and `androidx.sqlite:sqlite:2.7.0`). Legacy `android-database-sqlcipher` is deprecated and lacks 16 KB page alignment.
- **Confidence:** High.
- **Decision impact:** ADR-005 — direct `SQLiteOpenHelper` over `net.zetetic:sqlcipher-android:4.22.0` with FTS5 (no Room/KSP coupling risk on AGP 9.3.1).

### R-20261226-03 — Android toolchain & AndroidX versions
- **Date checked:** 2026-12-26
- **Official sources:** Google Maven (`compose-bom:2026.12.00`, `activity-compose:1.13.1`, `lifecycle-viewmodel-compose:2.11.1`, `navigation-compose:2.10.2`, `core-ktx:1.19.1`, `work-runtime-ktx:2.12.0`), Maven Central (`kotlinx-coroutines-android:1.11.0`, `kotlinx-serialization-json:1.13.0`, `pdfbox-android:2.0.27.0`), Android Developer AGP 9 built-in Kotlin migration guide.
- **Finding:** Local host caches AGP `9.3.1`, Gradle `9.5.0`, Kotlin `2.2.10`, SDK `36`, build-tools `36.0.0`, NDK `28.2.13676358`, and SDK CMake `3.31.6`. AGP 9 has built-in Kotlin and rejects legacy `org.jetbrains.kotlin.android`.
- **Confidence:** High (verified directly from Maven metadata XML and local cache).

### R-20261226-04 — Qwen3.5-2B & Qwen3-1.7B GGUF catalog facts
- **Date checked:** 2026-12-26
- **Official sources:** Hugging Face API (`Qwen/Qwen3.5-2B`, `Qwen/Qwen3-1.7B`, `unsloth/Qwen3.5-2B-GGUF?blobs=true`, `unsloth/Qwen3-1.7B-GGUF?blobs=true`)
- **Finding:**
  - `Qwen/Qwen3.5-2B`: `apache-2.0`, `unsloth/Qwen3.5-2B-GGUF/Qwen3.5-2B-Q4_K_M.gguf` = `1280835840` bytes, LFS SHA-256 `aaf42c8b7c3cab2bf3d69c355048d4a0ee9973d48f16c731c0520ee914699223`.
  - `Qwen/Qwen3-1.7B`: `apache-2.0`, `unsloth/Qwen3-1.7B-GGUF/Qwen3-1.7B-Q4_K_M.gguf` = `1107409472` bytes, LFS SHA-256 `b139949c5bd74937ad8ed8c8cf3d9ffb1e99c866c823204dc42c0d91fa181897`.
  - `unsloth/Qwen3.5-2B-GGUF/Qwen3.5-2B-Q8_0.gguf` = `2012012800` bytes, LFS SHA-256 `1b04acba824817554f4ce23639bc8495ff70453b8fcb047900c731521021f2c1`.
  - Note: Qwen3.5 uses `<think>...</think>` reasoning blocks and hybrid linear/full attention (`qwen35`). Verify on-device load/speed/memory before promoting any model to default.
- **Confidence:** High for metadata/checksums; unmeasured for Nothing Phone (2a) Plus speed/thermals.

### R-20261227-01 — Models for the work modes
- **Date checked:** 2026-12-27, from the model pages and their file listings on Hugging Face. Scores are the publishers' own unless noted. Nothing was measured on the phone.
- **Everyday, `unsloth/Qwen3.5-4B-GGUF`:** 2,740,937,888 B, Apache-2.0. MMLU-Pro 79.1 and IFEval 89.8, both with thinking on, which ELVYN leaves off by default.
- **Coding, `ibm-granite/granite-4.1-3b-GGUF`:** 2,099,501,664 B, Apache-2.0, April 2026. HumanEval+ 76.8 and IFEval 82.3 without a thinking step. Architecture `granite`, which the pinned llama.cpp supports; ELVYN's own allow-list did not.
- **Pentest, `hletrd/Qwen3.5-4B-Uncensored-GGUF`:** 2,741,241,920 B, Apache-2.0. The author reports refusals on 200 HarmBench prompts falling from 96% to 0% with thinking off, and IFEval 0.9, GSM8K 0.7 and MMLU 0.1 points lower than the original. Not checked independently.
- **Speed estimate:** about 4 tokens a second for a 4B model on a Nothing Phone (2a), a bandwidth estimate from aicanrun.com. The (2a) Plus is not listed.
- **Engine check:** `scripts/check_mode_models.sh` downloads each model, verifies its size and SHA-256, loads it with the pinned llama.cpp and asks one question.

### R-20261228-01 — A natural voice without a network
- **Date checked:** 2026-12-28, from the model pages on Hugging Face and by running the voices on a cloud computer.
- **Supertonic 3 (Supertone):** 99 million numbers, 31 languages with English and Hindi, without Malayalam. Code MIT, weights OpenRAIL-M. Reads letters, so it needs no list of pronunciations. Its GitHub page is archived.
- **Kokoro 82M:** Apache-2.0 weights, English and Hindi, as natural. **Piper, Kitten:** permissive weights or per voice, less natural. All three need eSpeak NG (GPL-3.0) for at least part of the words.
- **Malayalam:** nothing that is free to use, natural and small. MMS is not for commercial use, the small ones need eSpeak NG, Mozhi has about 5 GB. Judged by their pages, not heard.
- **Decision impact:** ADR-050.

### R-20261228-02 — A model that makes pictures on a phone
- **Date checked:** 2026-12-28, from the model pages, file listings and repositories. Times and memory were measured by us on a 4-core ARM server, not on a phone.
- **`lox9973/MiniT2I-B-16-MF-compact`** at `c7defbaeaace9cf68095b12a0cf046ffc16de3f7`: page says MIT, 315 million parameters, 512 x 512, four steps, T5 small encoder. The code (`PeppaKing8/minit2i-jax`, branch `mean_flow_distill`) is MIT. The makers' JAX upload of the few-step weights is tagged "other" without a text.
- **`Marqo/nsfw-image-detection-384`** at `0c26ec22111b83f106d72a55f611ec35962bcb65`: Apache-2.0, 5.6 million parameters. Our 12 ordinary pictures scored 0.04 to 0.11; from 0.4 on a picture is refused.
- **Compared:** LCM Dreamshaper v7, SDXS-512, AMD Nitro-1-SD. **Not compared:** DreamLite (CC BY-NC), SD-Turbo (Stability licence), SANA-Sprint (needs Gemma 2 2B), JuZhou (no weights).
- **Confidence:** high for sizes, digests and licences as published; none for speed and heat on the phone.
