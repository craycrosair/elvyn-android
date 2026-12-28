package com.elvyn.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream

class SafeFilesTest {
    init { TestTexts.useEnglish() }

    private val bytes = ByteArray(200_000) { it.toByte() }

    @Test
    fun aFileOverTheLimitIsNotReadIntoMemory() {
        assertArrayEquals(bytes, SafeFiles.readAtMost(ByteArrayInputStream(bytes), bytes.size))
        assertNull(SafeFiles.readAtMost(ByteArrayInputStream(bytes), bytes.size - 1))

        var served = 0L
        val endless = object : InputStream() {
            override fun read() = 0
            override fun read(b: ByteArray, off: Int, len: Int): Int = len.also { served += it }
        }
        assertNull(SafeFiles.readAtMost(endless, 1_000_000))
        assertTrue("$served", served < 1_200_000)
    }

    /** AUD-017: each of these was reported as a finished backup. */
    @Test
    fun onlyAnExactCopyCountsAsWritten() {
        val out = ByteArrayOutputStream()
        SafeFiles.writeAndCheck(bytes, { out }, { ByteArrayInputStream(out.toByteArray()) })

        val longerOldFile = bytes + 1
        for ((name, open, reopen) in listOf<Triple<String, () -> ByteArrayOutputStream?, () -> InputStream?>>(
            Triple("the place cannot be opened", { null }, { ByteArrayInputStream(bytes) }),
            Triple("it cannot be read back", { ByteArrayOutputStream() }, { null }),
            Triple("the end is missing", { ByteArrayOutputStream() }, { ByteArrayInputStream(bytes.copyOf(100_000)) }),
            Triple("an older, longer file shows through", { ByteArrayOutputStream() }, { ByteArrayInputStream(longerOldFile) }),
        )) {
            val error = runCatching { SafeFiles.writeAndCheck(bytes, open, reopen) }.exceptionOrNull()
            assertTrue("$name -> $error", error is IOException)
        }
    }
}
