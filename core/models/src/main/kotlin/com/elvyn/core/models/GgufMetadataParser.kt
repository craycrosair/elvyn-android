package com.elvyn.core.models

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.GgufMetadata
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pure-Kotlin streaming GGUF v2/v3 metadata parser.
 * Reads header and KV entries safely without allocating tensor buffers or invoking native code.
 * Guards against malicious string lengths, oversized arrays, and truncated files.
 */
object GgufMetadataParser {
    private const val GGUF_MAGIC_LE = 0x46554747 // "GGUF" little-endian
    private const val MAX_STRING_BYTES = 1_048_576L // 1 MiB cap per metadata string
    private const val MAX_KV_COUNT = 65_536L
    private const val MAX_ARRAY_SKIP = 4_194_304L
    private const val MAX_ARRAY_DEPTH = 8 // hostile nesting would otherwise overflow the stack

    /**
     * What the pinned llama.cpp can write replies with. `scripts/native_host_tests.sh` compares the list with its source.
     * Left out are models that only embed, classify, speak or draft for another model.
     */
    val SUPPORTED_ARCHITECTURES = setOf(
        "qwen", "qwen2", "qwen2moe", "qwen2vl", "qwen3", "qwen3moe", "qwen3next", "qwen3vl", "qwen3vlmoe", "qwen35", "qwen35moe",
        "llama", "llama4", "gemma", "gemma2", "gemma3", "gemma3n", "gemma4", "phi2", "phi3", "phimoe",
        "mistral3", "mistral4", "deepseek", "deepseek2", "deepseek32", "internlm2", "smollm3", "smallthinker",
        "starcoder", "starcoder2", "mellum", "command-r", "cohere2", "cohere2moe",
        "granite", "granitemoe", "granitehybrid", "granite_swa", "bailingmoe", "bailingmoe2", "bailingmoe3",
        "lfm2", "lfm2moe", "lfm3", "falcon", "falcon-h1", "gpt-oss", "olmo", "olmo2", "olmoe", "exaone", "exaone4",
        "ernie4_5", "ernie4_5-moe", "hunyuan-dense", "hunyuan-moe", "hunyuan_vl", "nemotron", "nemotron_h", "nemotron_h_moe",
        "minicpm", "minicpm3", "minicpm5_moe", "glm4", "glm4moe", "chatglm", "seed_oss", "stablelm", "apertus", "arcee",
        "bitnet", "jamba", "mamba", "mamba2",
    )

    /** A table with a row for each word, which llama.cpp reads from storage as it goes (`TENSOR_READ_LAZY`). */
    private const val ROWS_FROM_STORAGE = "per_layer_token_embd.weight"
    private val READS_ROWS_FROM_STORAGE = setOf("gemma4")
    private const val MAX_TENSORS = 65_536L

    /** What a photo reader calls itself. */
    const val PHOTO_READER = "clip"

    /** What the model for search by meaning calls itself. */
    const val MEANING = "bert"

    /** What Coco's own voice calls itself. */
    const val VOICE = "supertonic-tts"
    private const val ARCHITECTURE = "general.architecture"

    private val FILE_TYPE_LABELS = mapOf(
        0 to "F32", 1 to "F16", 2 to "Q4_0", 3 to "Q4_1",
        7 to "Q8_0", 8 to "Q8_1", 10 to "Q2_K", 11 to "Q3_K_S",
        12 to "Q3_K_M", 13 to "Q3_K_L", 14 to "Q4_K_S", 15 to "Q4_K_M",
        16 to "Q5_K_S", 17 to "Q5_K_M", 18 to "Q6_K", 19 to "IQ2_XXS",
        20 to "IQ2_XS", 21 to "Q2_K_S", 22 to "IQ3_XS", 23 to "IQ3_XXS",
        24 to "IQ1_S", 25 to "IQ4_NL", 26 to "IQ3_S", 27 to "IQ3_M",
        28 to "IQ2_S", 29 to "IQ2_M", 30 to "IQ4_XS", 31 to "IQ1_M",
        32 to "BF16", 36 to "TQ1_0", 37 to "TQ2_0", 38 to "MXFP4", 40 to "Q1_0", 41 to "Q2_0",
    )

    fun parse(file: File): ElvynResult<GgufMetadata> {
        if (!file.exists() || !file.isFile) {
            return ElvynResult.Err(ElvynError.NotFound("Model file", file.name))
        }
        return BufferedInputStream(FileInputStream(file), 64 * 1024).use { parse(it) }
    }

    fun parse(inputStream: InputStream): ElvynResult<GgufMetadata> {
        return try {
            val reader = GgufReader(DataInputStream(inputStream))
            val magic = reader.readIntLE()
            if (magic != GGUF_MAGIC_LE) {
                return ElvynResult.Err(ElvynError.CorruptModel("Invalid GGUF magic header (expected 'GGUF')."))
            }
            val version = reader.readIntLE()
            if (version !in 2..3) {
                return ElvynResult.Err(ElvynError.CorruptModel("Unsupported GGUF format version: $version (expected 2 or 3)."))
            }
            val tensorCount = reader.readLongLE()
            val kvCount = reader.readLongLE()
            if (tensorCount < 0 || kvCount < 0 || kvCount > MAX_KV_COUNT) {
                return ElvynResult.Err(ElvynError.CorruptModel("Implausible GGUF header counts (tensors=$tensorCount, kv=$kvCount)."))
            }

            val captured = mutableMapOf<String, Any?>()
            for (i in 0 until kvCount) {
                val keyLen = reader.readLongLE()
                if (keyLen < 0 || keyLen > 4096) {
                    return ElvynResult.Err(ElvynError.CorruptModel("Invalid GGUF metadata key length: $keyLen"))
                }
                val key = reader.readStringBytes(keyLen.toInt())
                val type = reader.readIntLE()
                val capture = shouldCaptureKey(key)
                val value = reader.readValue(type, capture = capture)
                if (capture) {
                    captured[key] = value
                }
            }

            val arch = (captured["general.architecture"] as? String)?.trim().orEmpty()
            if (arch.isEmpty()) {
                return ElvynResult.Err(ElvynError.CorruptModel("Missing required GGUF key 'general.architecture'."))
            }
            val ftype = (captured["general.file_type"] as? Number)?.toInt()
            val meta = GgufMetadata(
                version = version,
                tensorCount = tensorCount,
                kvCount = kvCount,
                architecture = arch,
                name = captured["general.name"] as? String,
                parameterCountLabel = captured["general.size_label"] as? String,
                quantization = ftype?.let { FILE_TYPE_LABELS[it] ?: "FTYPE_$it" },
                fileTypeCode = ftype,
                contextLength = findArchInt(captured, arch, ".context_length"),
                embeddingLength = findArchInt(captured, arch, ".embedding_length"),
                blockCount = findArchInt(captured, arch, ".block_count"),
                headCount = findArchInt(captured, arch, ".attention.head_count"),
                tokenizerModel = captured["tokenizer.ggml.model"] as? String,
                chatTemplate = captured["tokenizer.chat_template"] as? String,
                license = captured["general.license"] as? String,
                fromStorageBytes = if (arch in READS_ROWS_FROM_STORAGE) reader.sizeOfTensor(ROWS_FROM_STORAGE, tensorCount) else 0L,
            )
            ElvynResult.Ok(meta)
        } catch (e: EOFException) {
            ElvynResult.Err(ElvynError.CorruptModel("GGUF file is truncated inside metadata header.", e))
        } catch (e: IllegalArgumentException) {
            ElvynResult.Err(ElvynError.CorruptModel("Malformed GGUF metadata: ${e.message}", e))
        } catch (e: Exception) {
            ElvynResult.Err(ElvynError.CorruptModel("Failed to parse GGUF file: ${e.message}", e))
        }
    }

    fun isArchitectureSupported(arch: String): Boolean =
        arch.lowercase() in SUPPORTED_ARCHITECTURES

    /**
     * Why the beginning of a file already shows that it cannot be used, or null while nothing speaks against it.
     * A download asks after its first megabyte, so nobody waits for gigabytes that are then thrown away.
     */
    fun refuse(beginning: File, accepts: (kind: String) -> Boolean = ::isArchitectureSupported): ElvynError? = try {
        BufferedInputStream(FileInputStream(beginning), 64 * 1024).use { stream ->
            val reader = GgufReader(DataInputStream(stream))
            if (reader.readIntLE() != GGUF_MAGIC_LE) return ElvynError.CorruptModel("This is not a GGUF model file.")
            reader.readIntLE() // version
            reader.readLongLE() // tensors
            reader.readLongLE() // keys
            val firstKeyLength = reader.readLongLE()
            // The standard asks for this key first. A file that has another one there is judged when it is complete.
            if (firstKeyLength != ARCHITECTURE.length.toLong() || reader.readStringBytes(ARCHITECTURE.length) != ARCHITECTURE) return null
            val arch = reader.readValue(reader.readIntLE(), capture = true) as? String ?: return null
            if (accepts(arch.trim())) null else ElvynError.UnsupportedArchitecture(arch.trim().take(64))
        }
    } catch (_: Exception) {
        null
    }

    private fun shouldCaptureKey(key: String): Boolean =
        key.startsWith("general.") ||
            key == "tokenizer.ggml.model" ||
            key == "tokenizer.chat_template" ||
            key.endsWith(".context_length") ||
            key.endsWith(".embedding_length") ||
            key.endsWith(".block_count") ||
            key.endsWith(".attention.head_count")

    private fun findArchInt(captured: Map<String, Any?>, arch: String, suffix: String): Int? =
        (captured["$arch$suffix"] as? Number)?.toInt()

    private fun readValue(reader: GgufReader, type: Int, capture: Boolean): Any? =
        reader.readValue(type, capture)

    private class GgufReader(private val dis: DataInputStream) {
        private val buf2 = ByteArray(2)
        private val buf4 = ByteArray(4)
        private val buf8 = ByteArray(8)
        private val skipBuf = ByteArray(8192)

        fun readValue(type: Int, capture: Boolean, depth: Int = 0): Any? = when (type) {
            0 -> readU8() // UINT8
            1 -> dis.readByte().toInt() // INT8
            2 -> readU16LE() // UINT16
            3 -> readShortLE().toInt() // INT16
            4 -> readIntLE().toLong() and 0xFFFFFFFFL // UINT32
            5 -> readIntLE() // INT32
            6 -> java.lang.Float.intBitsToFloat(readIntLE()) // FLOAT32
            7 -> readU8() != 0 // BOOL
            8 -> { // STRING
                val len = readLongLE()
                require(len in 0..MAX_STRING_BYTES) { "String too large: $len" }
                if (capture) readStringBytes(len.toInt()) else {
                    skipExact(len)
                    null
                }
            }
            9 -> { // ARRAY (skip payload safely; tokenizer vocab arrays can be large)
                require(depth < MAX_ARRAY_DEPTH) { "Arrays nested too deeply" }
                val elemType = readIntLE()
                val count = readLongLE()
                require(count in 0..MAX_ARRAY_SKIP) { "Array too large: $count" }
                val fixedSize = fixedScalarSize(elemType)
                if (fixedSize > 0) {
                    skipExact(fixedSize.toLong() * count)
                } else {
                    for (i in 0 until count) {
                        readValue(elemType, capture = false, depth = depth + 1)
                    }
                }
                null
            }
            10 -> readLongLE() // UINT64
            11 -> readLongLE() // INT64
            12 -> java.lang.Double.longBitsToDouble(readLongLE()) // FLOAT64
            else -> throw IllegalArgumentException("Unknown GGUF value type: $type")
        }

        private fun fixedScalarSize(elemType: Int): Int = when (elemType) {
            0, 1, 7 -> 1
            2, 3 -> 2
            4, 5, 6 -> 4
            10, 11, 12 -> 8
            else -> -1
        }

        private fun skipExact(count: Long) {
            var remaining = count
            while (remaining > 0) {
                val toRead = minOf(remaining, skipBuf.size.toLong()).toInt()
                val n = dis.read(skipBuf, 0, toRead)
                if (n < 0) throw EOFException("Unexpected EOF while skipping $remaining bytes")
                remaining -= n
            }
        }

        /** Bytes of the tensor [name], or 0 when the list of tensors does not say. Tensors lie one after another. */
        fun sizeOfTensor(name: String, count: Long): Long = try {
            require(count in 0..MAX_TENSORS)
            var start = -1L
            val starts = LongArray(count.toInt()) {
                val nameLength = readLongLE()
                require(nameLength in 0..4096)
                val found = readStringBytes(nameLength.toInt()) == name
                val dimensions = readIntLE()
                require(dimensions in 0..8)
                skipExact(dimensions * 8L + 4) // the sizes and the type
                readLongLE().also { if (found) start = it }
            }
            if (start < 0) 0L else starts.filter { it > start }.minOrNull()?.minus(start) ?: 0L
        } catch (_: Exception) {
            0L
        }

        fun readStringBytes(len: Int): String {
            val bytes = ByteArray(len)
            dis.readFully(bytes)
            return String(bytes, Charsets.UTF_8)
        }

        fun readU8(): Int = dis.readUnsignedByte()

        fun readShortLE(): Short {
            dis.readFully(buf2)
            return ByteBuffer.wrap(buf2).order(ByteOrder.LITTLE_ENDIAN).short
        }

        fun readU16LE(): Int = readShortLE().toInt() and 0xFFFF

        fun readIntLE(): Int {
            dis.readFully(buf4)
            return ByteBuffer.wrap(buf4).order(ByteOrder.LITTLE_ENDIAN).int
        }

        fun readLongLE(): Long {
            dis.readFully(buf8)
            return ByteBuffer.wrap(buf8).order(ByteOrder.LITTLE_ENDIAN).long
        }
    }
}
