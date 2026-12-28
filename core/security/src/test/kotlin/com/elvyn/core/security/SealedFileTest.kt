package com.elvyn.core.security

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Random

class SealedFileTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val key = ByteArray(32) { it.toByte() }

    private fun bytes(size: Int) = ByteArray(size).also { Random(size.toLong()).nextBytes(it) }

    private fun read(file: File, key: ByteArray = this.key, label: String = "chat 1"): ByteArray? =
        SealedFile.read(file, key, label) { ByteBuffer.allocateDirect(it.toInt()) }?.let { b -> ByteArray(b.remaining()).also(b::get) }

    private fun refuses(what: String, read: () -> Unit) = assertTrue(what, runCatching(read).exceptionOrNull() is IOException)

    @Test
    fun whatIsWrittenComesBackInEverySize() {
        val file = File(folder.root, "x")
        for (size in listOf(1, 1000, (1 shl 20) - 1, 1 shl 20, (1 shl 20) + 1, 3 * (1 shl 20) + 77)) {
            val data = bytes(size)
            SealedFile.write(file, key, "chat 1", ByteBuffer.wrap(data))
            assertArrayEquals("$size bytes", data, read(file))
        }
        assertEquals("no half file stays", listOf("x"), folder.root.list()!!.toList())
    }

    @Test
    fun theTextIsNotInTheFileAndTwoFilesDiffer() {
        val a = File(folder.root, "a")
        val b = File(folder.root, "b")
        val data = "the lighthouse keeper".repeat(500).toByteArray()
        SealedFile.write(a, key, "chat 1", ByteBuffer.wrap(data))
        SealedFile.write(b, key, "chat 1", ByteBuffer.wrap(data))
        assertFalse(String(a.readBytes(), Charsets.ISO_8859_1).contains("lighthouse"))
        assertFalse(a.readBytes().contentEquals(b.readBytes()))
    }

    @Test
    fun aChangedShortenedOrForeignFileIsRefused() {
        val file = File(folder.root, "x")
        val piece = 1 shl 20
        SealedFile.write(file, key, "chat 1", ByteBuffer.wrap(bytes(2 * piece + 500)))
        val good = file.readBytes()

        refuses("another key") { read(file, key = ByteArray(32)) }
        refuses("another chat") { read(file, label = "chat 2") }
        for (at in listOf(0, 10, 40, 44, 5000, good.size - 1)) {
            file.writeBytes(good.copyOf().also { it[at] = (it[at] + 1).toByte() })
            refuses("byte $at changed") { read(file) }
        }
        file.writeBytes(good.copyOf(good.size - 1))
        refuses("cut short") { read(file) }
        // The first two pieces change places.
        val head = 44
        val sealed = piece + 16
        file.writeBytes(good.copyOfRange(0, head) + good.copyOfRange(head + sealed, head + 2 * sealed) + good.copyOfRange(head, head + sealed) + good.copyOfRange(head + 2 * sealed, good.size))
        refuses("pieces swapped") { read(file) }

        file.writeBytes(good)
        assertNull("no room for it", SealedFile.read(file, key, "chat 1") { null })
    }
}
