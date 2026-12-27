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
    fun parsesValidGgufV3MetadataAndRamFit() {
        val bytes = buildMinimalGguf("qwen35", "Qwen3.5-2B", 262_144)
        val res = GgufMetadataParser.parse(ByteArrayInputStream(bytes))
        assertTrue(res.isOk)
        val meta = res.getOrNull()!!
        assertEquals(3, meta.version)
        assertEquals("qwen35", meta.architecture)
        assertEquals("Q4_K_M", meta.quantization)
        assertEquals(262_144, meta.contextLength)
        assertTrue(GgufMetadataParser.isArchitectureSupported(meta.architecture))

        val fit = GgufMetadataParser.estimateRamFit(1_280_835_840L, 4096, meta, 12_288L)
        assertTrue(fit.estimatedTotalMb > 1200L)
        assertTrue(fit.note.contains("ESTIMATE"))
    }

    @Test
    fun rejectsBadMagicAndTruncatedHeader() {
        assertTrue(GgufMetadataParser.parse(ByteArrayInputStream("NOPE1234".toByteArray())).isErr)
        val truncated = buildMinimalGguf("qwen3", "Test", 4096).copyOf(16)
        assertTrue(GgufMetadataParser.parse(ByteArrayInputStream(truncated)).isErr)
        assertFalse(GgufMetadataParser.isArchitectureSupported("unknown_mystery_arch"))
    }
}
