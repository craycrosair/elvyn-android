package com.elvyn.core.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

class GgufMetadataParserTest {
    private fun writeIntLE(out: ByteArrayOutputStream, v: Int) {
        out.write(ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(v).array())
    }

    private fun writeLongLE(out: ByteArrayOutputStream, v: Long) {
        out.write(ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putLong(v).array())
    }

    private fun writeString(out: ByteArrayOutputStream, s: String) {
        val b = s.toByteArray(Charsets.UTF_8)
        writeLongLE(out, b.size.toLong())
        out.write(b)
    }

    private fun buildMinimalGguf(arch: String, name: String, ctxLen: Int): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("GGUF".toByteArray(Charsets.US_ASCII))
        writeIntLE(out, 3) // version
        writeLongLE(out, 42L) // tensor count
        writeLongLE(out, 4L) // kv count

        writeString(out, "general.architecture")
        writeIntLE(out, 8) // STRING
        writeString(out, arch)

        writeString(out, "general.name")
        writeIntLE(out, 8)
        writeString(out, name)

        writeString(out, "general.file_type")
        writeIntLE(out, 4) // UINT32
        writeIntLE(out, 15) // Q4_K_M

        writeString(out, "$arch.context_length")
        writeIntLE(out, 4)
        writeIntLE(out, ctxLen)
        return out.toByteArray()
    }

    @Test
    fun parsesValidGgufV3Metadata() {
        val bytes = buildMinimalGguf("qwen35", "Qwen3.5-2B", 262_144)
        val res = GgufMetadataParser.parse(ByteArrayInputStream(bytes))
        assertTrue(res.isOk)
        val meta = res.getOrNull()!!
        assertEquals(3, meta.version)
        assertEquals("qwen35", meta.architecture)
        assertEquals("Q4_K_M", meta.quantization)
        assertEquals(262_144, meta.contextLength)
        assertTrue(GgufMetadataParser.isArchitectureSupported(meta.architecture))
    }

    @Test
    fun rejectsBadMagicAndTruncatedHeader() {
        assertTrue(GgufMetadataParser.parse(ByteArrayInputStream("NOPE1234".toByteArray())).isErr)
        val truncated = buildMinimalGguf("qwen3", "Test", 4096).copyOf(16)
        assertTrue(GgufMetadataParser.parse(ByteArrayInputStream(truncated)).isErr)
        assertFalse(GgufMetadataParser.isArchitectureSupported("unknown_mystery_arch"))
    }

    /** The list of tensors follows the keys: name, number of sizes, sizes, type, place in the file. */
    private fun withTensors(gguf: ByteArray, vararg tensors: Pair<String, Long>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(gguf, 0, 8)
        writeLongLE(out, tensors.size.toLong())
        out.write(gguf, 16, gguf.size - 16)
        for ((name, offset) in tensors) {
            writeString(out, name)
            writeIntLE(out, 2)
            writeLongLE(out, 8960L)
            writeLongLE(out, 262_144L)
            writeIntLE(out, 8)
            writeLongLE(out, offset)
        }
        return out.toByteArray()
    }

    private fun fromStorage(bytes: ByteArray) = GgufMetadataParser.parse(ByteArrayInputStream(bytes)).getOrNull()!!.fromStorageBytes

    @Test
    fun knowsWhichPartOfAModelStaysInStorage() {
        val gemma = buildMinimalGguf("gemma4", "Gemma 4 E2B", 131_072)
        val table = "per_layer_token_embd.weight"
        assertEquals(700L, fromStorage(withTensors(gemma, "output_norm.weight" to 0L, "blk.0.ffn_up.weight" to 800L, table to 100L)))
        assertEquals("the last tensor has no known end", 0L, fromStorage(withTensors(gemma, "a" to 0L, table to 100L)))
        assertEquals("a list that is cut off is not trusted", 0L, fromStorage(gemma))
        val other = buildMinimalGguf("qwen35", "Qwen", 4096)
        assertEquals("the engine copies it for other models", 0L, fromStorage(withTensors(other, table to 0L, "b" to 100L)))
    }

    @Test
    fun refusesAnUnusableFileByItsBeginning() {
        fun refuse(bytes: ByteArray) = java.io.File.createTempFile("model", ".part").run {
            try {
                writeBytes(bytes)
                GgufMetadataParser.refuse(this)
            } finally {
                delete()
            }
        }
        assertEquals(null, refuse(buildMinimalGguf("gemma4", "Gemma", 4096)))
        assertEquals("a beginning is enough", null, refuse(buildMinimalGguf("lfm3", "LFM", 4096).copyOf(80)))
        assertTrue(refuse(buildMinimalGguf("bert", "An embedding model", 512)) is com.elvyn.core.common.ElvynError.UnsupportedArchitecture)
        assertTrue(refuse("<html>Sign in</html>".toByteArray()) is com.elvyn.core.common.ElvynError.CorruptModel)
        assertEquals("too short to tell", null, refuse("GGUF".toByteArray()))
    }
}
