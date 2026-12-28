package com.elvyn.app

import com.elvyn.core.inference.ChatStorage
import com.elvyn.core.security.SealedFile
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * What the model has read of each chat, in encrypted files, so that an old chat goes on at once instead of being read
 * again (ADR-038). Every file can be lost without losing anything of the chat.
 *
 * [key] is called on the first use, because it comes from the database.
 */
class SavedChats(
    private val folder: File,
    private val freeBytes: () -> Long,
    private val mostBytes: Long = 600L * 1024 * 1024,
    key: () -> ByteArray,
) : ChatStorage {
    private val key by lazy(key)

    @Synchronized
    override fun save(chat: String, stamp: String, data: ByteBuffer) {
        val size = data.remaining().toLong()
        if (size > mostBytes || freeBytes() - size < KEEP_FREE_BYTES) return
        folder.mkdirs()
        // One place for each chat: what another model had read of it is older than this.
        forget(chat)
        makeRoom(size)
        SealedFile.write(File(folder, name(chat) + "." + name(stamp).take(8)), key, "$chat|$stamp", data)
    }

    @Synchronized
    override fun load(chat: String, stamp: String, allocate: (Long) -> ByteBuffer?): Boolean {
        val file = File(folder, name(chat) + "." + name(stamp).take(8))
        if (!file.exists()) return false
        return try {
            (SealedFile.read(file, key, "$chat|$stamp", allocate) != null).also { if (it) file.setLastModified(System.currentTimeMillis()) }
        } catch (_: IOException) {
            file.delete()
            false
        }
    }

    @Synchronized
    fun forget(chat: String) {
        folder.listFiles { f -> f.name.startsWith(name(chat)) }?.forEach { it.delete() }
    }

    @Synchronized
    fun clear() {
        folder.listFiles()?.forEach { it.delete() }
    }

    /** The chats that were used longest ago go first. */
    private fun makeRoom(size: Long) {
        val files = folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        var total = size
        for (file in files) {
            total += file.length()
            if (total > mostBytes) file.delete()
        }
    }

    /** A file name that says nothing about the chat. */
    private fun name(text: String): String =
        MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(16).joinToString("") { "%02x".format(it) }

    companion object {
        /** The phone needs room for itself, and Android slows down when its storage is nearly full. */
        const val KEEP_FREE_BYTES = 1_500L * 1024 * 1024
    }
}
