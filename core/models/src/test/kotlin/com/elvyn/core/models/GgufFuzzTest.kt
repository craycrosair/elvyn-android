package com.elvyn.core.models

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random

class GgufFuzzTest {
    @Test
    fun fuzzMalformedAndOverflowHeadersNeverCrash() {
        val rng = Random(42)
        // 1. Random garbage buffers
        repeat(150) {
            val len = rng.nextInt(0, 256)
            val bytes = rng.nextBytes(len)
            val res = GgufMetadataParser.parse(ByteArrayInputStream(bytes))
            // Must return typed Err (or extremely unlikely Ok), never throw.
            assertTrue(res.isErr || res.isOk)
        }
        // 2. Valid magic + hostile huge kvCount / string length / array count
        val hostileConfigs = listOf(
            Triple(3, Long.MAX_VALUE, Long.MAX_VALUE),
            Triple(3, 1L, 1_000_000L),
            Triple(2, -5L, 10L),
            Triple(99, 1L, 1L),
            Triple(3, 1L, -1L),
        )
        for ((ver, tensors, kv) in hostileConfigs) {
            val buf = ByteBuffer.allocate(24).order(ByteOrder.LITTLE_ENDIAN)
            buf.put("GGUF".toByteArray(Charsets.US_ASCII))
            buf.putInt(ver)
            buf.putLong(tensors)
            buf.putLong(kv)
            val res = GgufMetadataParser.parse(ByteArrayInputStream(buf.array()))
            assertTrue("Expected error for hostile header ($ver, $tensors, $kv)", res.isErr)
        }
    }

    /** AUD-004 regression: nested arrays used to recurse until StackOverflowError, which is not an Exception. */
    @Test
    fun deeplyNestedArraysAreRejectedInsteadOfOverflowingTheStack() {
        val levels = 200_000
        val buf = ByteBuffer.allocate(24 + 8 + 1 + 4 + 12 * levels).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("GGUF".toByteArray(Charsets.US_ASCII)).putInt(3).putLong(0).putLong(1)
        buf.putLong(1).put('a'.code.toByte()).putInt(9)
        repeat(levels) { buf.putInt(9).putLong(1) }
        assertTrue(GgufMetadataParser.parse(ByteArrayInputStream(buf.array())).isErr)
    }
}
