package com.elvyn.app

import com.elvyn.core.database.MeaningText
import com.elvyn.core.inference.MeaningEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

class MeaningsTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val file by lazy { File(folder.root, "meaning.gguf").apply { writeText("model") } }

    /** The first number says how much a text is about animals, the second how much it is about money. */
    private class Engine(val loads: Boolean = true) : MeaningEngine {
        val read: MutableList<String> = Collections.synchronizedList(ArrayList<String>())
        var tries = 0
        var freed = 0
        override fun load(file: File) = loads.also { tries++ }
        override fun of(text: String): ByteArray? {
            read += text
            return when {
                "unreadable" in text -> null
                "dog" in text || "pet" in text -> byteArrayOf(127, 10)
                "rent" in text -> byteArrayOf(5, 127)
                else -> byteArrayOf(80, 80)
            }
        }
        override fun free() { freed++ }
    }

    private class Store(vararg texts: String, val refuses: Boolean = false) : MeaningStore {
        val texts = texts.mapIndexed { i, t -> MeaningText("messages", i + 1L, t) }
        val vectors: MutableMap<Long, ByteArray> = ConcurrentHashMap()
        override fun unread(limit: Int) = texts.filter { it.rowId !in vectors }.take(limit)
        override fun put(texts: List<Pair<MeaningText, ByteArray>>) { if (!refuses) for ((t, v) in texts) vectors[t.rowId] = v }
        override fun each(kind: String, use: (Long, ByteArray) -> Unit) = vectors.toSortedMap().forEach { (row, v) -> use(row, v) }
        override fun clear() = vectors.clear()
    }

    @After
    fun stop() = scope.cancel()

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(5)
        }
    }

    @Test
    fun readsEveryTextOnceAndFindsTheClosestFirst() {
        val store = Store("my dog is old", "the rent is due", "about both", "unreadable", *Array(20) { "filler $it" })
        val engine = Engine()
        val meanings = Meanings(store, engine, file, scope) { true }
        meanings.catchUp()
        until("all are read") { store.vectors.size == store.texts.size }
        assertEquals(store.texts.size, engine.read.size)
        assertEquals("an unreadable text is not tried again", 0, store.vectors.getValue(4).size)

        val found = meanings.near("a pet", "messages", atLeast = 0.5f)
        assertEquals(1L, found.first().rowId)
        assertEquals(1f, found.first().likeness, 0.01f)
        assertFalse("too far away", found.any { it.rowId == 2L || it.rowId == 4L })
        meanings.near("a pet", "memories", atLeast = 0.5f)
        assertEquals("one question is read once", store.texts.size + 1, engine.read.size)
    }

    @Test
    fun withoutTheFileNothingHappens() {
        val engine = Engine()
        val meanings = Meanings(Store("my dog"), engine, File(folder.root, "missing"), scope) { true }
        meanings.catchUp()
        assertTrue(meanings.near("a pet", "messages", 0f).isEmpty())
        assertEquals(0, engine.tries)
    }

    @Test
    fun waitsWhileThePhoneIsBusy() {
        val store = Store("my dog")
        val meanings = Meanings(store, Engine(), file, scope) { false }
        meanings.catchUp()
        Thread.sleep(100)
        assertTrue(store.vectors.isEmpty())
    }

    @Test
    fun aFileThatDoesNotLoadIsTriedOnce() {
        val engine = Engine(loads = false)
        val meanings = Meanings(Store("my dog"), engine, file, scope) { true }
        meanings.catchUp()
        until("it was tried") { engine.tries == 1 }
        repeat(3) { assertTrue(meanings.near("a pet $it", "messages", 0f).isEmpty()) }
        assertEquals(1, engine.tries)
    }

    /** It would use the battery for ever otherwise. */
    @Test
    fun stopsWhenTheDatabaseTakesNothing() {
        val engine = Engine()
        Meanings(Store("my dog", refuses = true), engine, file, scope) { true }.catchUp()
        until("it was read") { engine.read.size == 1 }
        Thread.sleep(100)
        assertEquals(1, engine.read.size)
    }

    @Test
    fun removingItDeletesTheFileAndWhatWasRead() {
        val store = Store("my dog")
        val engine = Engine()
        val meanings = Meanings(store, engine, file, scope) { true }
        meanings.catchUp()
        until("it is read") { store.vectors.size == 1 }
        runBlocking { meanings.remove() }
        assertFalse(file.exists() || meanings.isReady)
        assertTrue(store.vectors.isEmpty())
        assertEquals(1, engine.freed)
    }

    @Test
    fun aPromptStaysAsLongAsItWas() {
        assertEquals(listOf("w1", "n1", "w2", "w3"), Meanings.together(listOf("w1", "w2", "w3", "w4"), listOf("n1", "w2"), 4) { it })
        assertEquals(listOf("n1"), Meanings.together(emptyList(), listOf("n1"), 4) { it })
    }
}
