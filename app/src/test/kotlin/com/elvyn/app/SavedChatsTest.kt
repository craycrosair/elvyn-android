package com.elvyn.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer

class SavedChatsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private var free = 100L * 1024 * 1024 * 1024
    private val dir get() = File(folder.root, "saved")
    private val chats by lazy { SavedChats(dir, { free }, mostBytes = 10_000) { ByteArray(32) { 7 } } }

    private fun save(chat: String, size: Int = 3_000, stamp: String = "model") {
        chats.save(chat, stamp, ByteBuffer.wrap(ByteArray(size) { chat.hashCode().toByte() }))
        dir.listFiles()!!.forEach { it.setLastModified(it.lastModified() - 10_000) } // so that the order is certain
    }

    private fun has(chat: String, stamp: String = "model"): Boolean {
        var bytes: ByteBuffer? = null
        val found = chats.load(chat, stamp) { size -> ByteBuffer.allocate(size.toInt()).also { bytes = it } }
        if (found) assertEquals(chat.hashCode().toByte(), bytes!!.get(0))
        return found
    }

    @Test
    fun aChatComesBackForTheSameModelOnly() {
        save("chat a")
        assertTrue(has("chat a"))
        assertFalse(has("chat b"))
        assertFalse("another model or version", has("chat a", stamp = "other"))
        save("chat a", stamp = "other")
        assertEquals("one place for each chat", 1, dir.list()!!.size)
        assertFalse("the name says nothing", dir.list()!!.single().contains("chat"))
    }

    @Test
    fun theOldestGoFirstWhenTheyTakeTooMuchRoom() {
        for (chat in listOf("a", "b", "c")) save(chat)
        assertTrue("used again, so not the oldest any more", has("a"))
        save("d")
        assertEquals(listOf(true, false, true, true), listOf("a", "b", "c", "d").map { has(it) })
        save("huge", size = 20_000)
        assertFalse(has("huge"))
        free = SavedChats.KEEP_FREE_BYTES + 100
        save("e")
        assertFalse("the phone is nearly full", has("e"))
    }

    @Test
    fun deletedChatsLeaveNothing() {
        save("a")
        save("b")
        chats.forget("a")
        assertEquals(listOf(false, true), listOf("a", "b").map { has(it) })
        chats.clear()
        assertEquals(0, dir.list()!!.size)
    }

    @Test
    fun aDamagedFileIsThrownAway() {
        save("a")
        dir.listFiles()!!.single().let { it.writeBytes(it.readBytes().also { b -> b[100] = (b[100] + 1).toByte() }) }
        assertFalse(has("a"))
        assertEquals(0, dir.list()!!.size)
    }
}
