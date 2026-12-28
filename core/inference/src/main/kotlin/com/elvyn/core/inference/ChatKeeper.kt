package com.elvyn.core.inference

import java.nio.ByteBuffer

/** Memory outside Java's own, which is too small for what a model has read of a long chat. */
class NativeBytes(val buffer: ByteBuffer, private val free: (ByteBuffer) -> Unit) : AutoCloseable {
    private var open = true

    override fun close() {
        if (open) free(buffer)
        open = false
    }
}

/** Where a chat waits while another one is answered. [stamp] names the model and all that must be the same for it to fit. */
interface ChatStorage {
    fun save(chat: String, stamp: String, data: ByteBuffer)

    /** Null when there is none or it cannot be used. [allocate] gives memory for a size, or null when it is too much. */
    fun load(chat: String, stamp: String, allocate: (Long) -> ByteBuffer?): Boolean
}

/**
 * Puts away what the model has read of a chat before another chat takes its place, and brings it back later, so that the
 * model need not read an old chat again. Only a head start: whenever something fails, the chat is read as before.
 *
 * Every call must hold the lock and run on the thread that the engine's other work has.
 */
internal class ChatKeeper(
    private val engine: InferenceEngine,
    private val storage: ChatStorage,
    private val freeMemory: () -> Long?,
) {
    private var current: String? = null

    /** Whether the model has read or written something since [current] was put away. */
    private var changed = false

    /** Before the model reads a prompt of [chat]. Null for a prompt that belongs to no chat. */
    fun switchTo(chat: String?, stamp: String) {
        if (chat != null && chat == current) return
        putAway(stamp)
        current = chat
        if (chat != null) quietly { bringBack(chat, stamp) }
    }

    fun worked() {
        changed = current != null
    }

    fun putAway(stamp: String) {
        val chat = current ?: return
        if (!changed) return
        changed = false
        quietly {
            // Twice as much must be free, because the rest of the phone goes on meanwhile.
            engine.packChat(LEAST_TOKENS, mostBytes())?.use { storage.save(chat, stamp, it.buffer) }
        }
    }

    /** The model is gone, or the chat was deleted. What the engine still holds belongs to nobody and is not put away. */
    fun forget() {
        current = null
        changed = false
    }

    private fun bringBack(chat: String, stamp: String) {
        var bytes: NativeBytes? = null
        try {
            val loaded = storage.load(chat, stamp) { size -> if (size > mostBytes()) null else engine.allocate(size).also { bytes = it }?.buffer }
            if (loaded) bytes?.let(engine::unpackChat)
        } finally {
            bytes?.close()
        }
    }

    private fun mostBytes(): Long = freeMemory()?.let { it / 2 } ?: Long.MAX_VALUE

    private inline fun quietly(work: () -> Unit) {
        try {
            work()
        } catch (_: Exception) {
            // the chat is read again
        }
    }

    companion object {
        /** A slow phone reads about 20 in a second, so more than this is worth a file. */
        const val LEAST_TOKENS = 200
    }
}
