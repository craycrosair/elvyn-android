package com.elvyn.app

import com.elvyn.core.database.MeaningText
import com.elvyn.core.database.Near
import com.elvyn.core.inference.MeaningEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors

/** What was read of each text. Implemented by the database repository. */
interface MeaningStore {
    fun unread(limit: Int): List<MeaningText>
    fun put(texts: List<Pair<MeaningText, ByteArray>>)
    fun each(kind: String, use: (rowId: Long, vector: ByteArray) -> Unit)
    fun clear()
}

/**
 * Finds texts by what they mean (ADR-039). A small model reads each text once, while the phone has nothing better to do.
 * Works only once the user downloaded that model to [file]; until then every search finds words alone.
 */
class Meanings(
    private val store: MeaningStore,
    private val engine: MeaningEngine,
    private val file: File,
    private val scope: CoroutineScope,
    /** False while a reply is written, or when the phone is hot or short of memory. */
    private val mayRead: () -> Boolean,
) {
    // One thread, because the engine keeps what belongs to it.
    private val thread = Executors.newSingleThreadExecutor { Thread(it, "elvyn-meaning").apply { isDaemon = true } }.asCoroutineDispatcher()

    // Touched only on the thread.
    private var loaded = false
    private var broken = false
    private var lastQuestion: Pair<String, ByteArray>? = null
    private var rest: Job? = null

    private var reading: Job? = null

    val isReady: Boolean get() = file.exists()

    /** Reads what has not been read yet, a little at a time. Returns at once and may be called at any time. */
    @Synchronized
    fun catchUp() {
        if (!isReady || reading?.isActive == true) return
        reading = scope.launch {
            try {
                readAll()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // The database can be closing for a factory reset. What is missing is read after the next start.
            }
        }
    }

    private suspend fun readAll() {
        var stored: List<MeaningText>? = null
        while (isReady) {
            if (!mayRead()) {
                delay(WAIT_MS)
                continue
            }
            val texts = store.unread(AT_ONCE)
            if (texts.isEmpty() || texts == stored) return // the second when the database does not take them
            val read = ArrayList<Pair<MeaningText, ByteArray>>()
            for (text in texts) {
                if (!mayRead()) break
                // A text that cannot be read is stored as empty, or it would be tried for ever.
                val vector = withContext(thread) { if (open()) engine.of(text.content) ?: ByteArray(0) else null } ?: return
                read += text to vector
            }
            store.put(read)
            if (read.size == texts.size) stored = texts
        }
    }

    /** Rows of [kind] that say something like [question], the closest first. Blocks for a moment. */
    fun near(question: String, kind: String, atLeast: Float): List<Near> {
        if (!isReady || question.trim().length < SHORTEST) return emptyList()
        val asked = runBlocking(thread) {
            lastQuestion?.takeIf { it.first == question }?.second
                ?: (if (open()) engine.of(question) else null)?.also { lastQuestion = question to it }
        } ?: return emptyList()
        val found = ArrayList<Near>()
        store.each(kind) { row, vector ->
            val likeness = MeaningEngine.likeness(asked, vector)
            if (likeness >= atLeast) found += Near(row, likeness)
        }
        found.sortByDescending { it.likeness }
        return found.take(MOST)
    }

    /** Deletes the model and all that it read. */
    suspend fun remove() {
        synchronized(this) { reading }?.cancelAndJoin()
        withContext(thread) {
            close()
            broken = false
            file.delete()
        }
        store.clear()
    }

    private fun open(): Boolean {
        if (!loaded && !broken) {
            loaded = engine.load(file)
            broken = !loaded
        }
        rest?.cancel()
        if (loaded) rest = scope.launch { delay(REST_MS); withContext(thread) { close() } }
        return loaded
    }

    private fun close() {
        if (loaded) engine.free()
        loaded = false
        lastQuestion = null
    }

    companion object {
        /** On the ARM server right notes scored 0.59 to 0.76 and unrelated ones up to 0.62, so a list may show some that are off. */
        const val FOR_A_LIST = 0.56f

        /** What goes to the model without anyone looking has to be closer. */
        const val FOR_A_PROMPT = 0.62f

        /** More than this in a prompt would push out what was found by words. */
        const val MOST_IN_A_PROMPT = 2

        /**
         * At most [limit] of both: the best one found by words, then those found by meaning, then the other words.
         * A prompt so stays as long as it was.
         */
        fun <T> together(byWords: List<T>, near: List<T>, limit: Int, id: (T) -> String): List<T> =
            (byWords.take(1) + near + byWords.drop(1)).distinctBy(id).take(limit)

        private const val SHORTEST = 3
        private const val MOST = 300
        private const val AT_ONCE = 8
        private const val WAIT_MS = 10_000L
        private const val REST_MS = 60_000L
    }
}
