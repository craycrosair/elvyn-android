package com.elvyn.app

import com.elvyn.core.inference.VoiceEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class NaturalVoiceTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val file by lazy { File(folder.root, "voice.gguf").apply { writeText("voice") } }
    private val opened = ArrayList<NaturalVoice>()

    /** Says each text as one sample for every letter. */
    private class Engine(val works: Boolean = true, val secondsForASecond: Double = 0.0) : VoiceEngine {
        val said: MutableList<String> = Collections.synchronizedList(ArrayList<String>())
        val steps: MutableList<Int> = Collections.synchronizedList(ArrayList<Int>())
        @Volatile var hold: CountDownLatch? = null
        @Volatile var loads = 0
        @Volatile var frees = 0
        @Volatile var stops = 0
        override fun load(file: File) = RATE.takeIf { works }.also { loads++ }
        override fun say(text: String, language: String, voice: String, speed: Float, steps: Int): FloatArray? {
            said += "$voice $language $text"
            this.steps += steps
            hold?.await(5, TimeUnit.SECONDS)
            Thread.sleep((text.length * 1000.0 / RATE * secondsForASecond).toLong())
            return if (hold != null && stops > 0) null else FloatArray(text.length) { 0.5f }
        }
        override fun stop() { stops++; hold?.countDown() }
        override fun free() { frees++ }
    }

    private class Loudspeaker : Speaker {
        val played: MutableList<Int> = Collections.synchronizedList(ArrayList<Int>())
        @Volatile var finishes = 0
        override fun play(sound: FloatArray, rate: Int) { played += sound.count { it != 0f } }
        override fun finish(): Boolean { finishes++; return true }
        override fun stop() = Unit
        override fun close() = Unit
    }

    private class Listener : NaturalVoice.Listener {
        val done: MutableList<Int> = Collections.synchronizedList(ArrayList<Int>())
        val lost: MutableList<String> = Collections.synchronizedList(ArrayList<String>())
        override fun onSaid(turn: Int) { done += turn }
        override fun onBroken(turn: Int, texts: List<String>) { lost += texts }
    }

    private val speaker = Loudspeaker()
    private val listener = Listener()

    private fun voice(engine: Engine, mayLoad: Boolean = true, restMs: Long = 60_000) =
        NaturalVoice(engine, speaker, file, { mayLoad }, restMs).also { opened += it }

    @After
    fun close() = opened.forEach(NaturalVoice::close)

    private fun until(what: String, done: () -> Boolean) {
        val end = System.currentTimeMillis() + 5_000
        while (!done()) {
            assertTrue(what, System.currentTimeMillis() < end)
            Thread.sleep(5)
        }
    }

    @Test
    fun textsAreSaidInOrderAndEachIsReportedOnce() {
        val engine = Engine()
        val voice = voice(engine)
        voice.say(1, "This is the first sentence. And here comes another one.", "en", "F3", listener)
        voice.say(1, "🎉", "en", "F3", listener)
        voice.say(1, "The end.", "en", "F3", listener)
        until("all three are reported, also the one without sound") { listener.done.size == 3 }
        assertEquals(listOf("F3 en This is the first sentence.", "F3 en And here comes another one.", "F3 en The end."), engine.said)
        assertEquals(listOf(27, 27, 8), speaker.played)
        assertEquals(1, engine.loads)
        assertTrue("the last one waits until it was heard", speaker.finishes > 0)
    }

    @Test
    fun aStopEndsTheSentenceAndNothingOldIsHeardAgain() {
        val engine = Engine().apply { hold = CountDownLatch(1) }
        val voice = voice(engine)
        voice.say(1, "An old sentence that is long enough. And one more of them.", "en", "F1", listener)
        until("it speaks") { engine.said.isNotEmpty() }
        voice.stop()
        engine.hold = null
        voice.say(2, "New.", "en", "F1", listener)
        until("the new one is said") { listener.done.isNotEmpty() }
        assertEquals(listOf(2), listener.done)
        assertEquals(listOf(4), speaker.played)
        assertEquals("F1 en New.", engine.said.last())
        assertEquals(2, engine.said.size)
    }

    @Test
    fun aVoiceThatDoesNotWorkHandsEverythingBack() {
        val voice = voice(Engine(works = false))
        assertEquals("en", voice.languageFor("Hello"))
        voice.say(1, "Hello.", "en", "F1", listener)
        until("the text comes back") { "Hello." in listener.lost }
        assertNull("it is not tried again and again", voice.languageFor("Hello"))
        voice.arrived()
        assertEquals("a new file may work", "en", voice.languageFor("Hello"))
    }

    @Test
    fun itIsUsedOnlyWhereItCan() {
        assertNull("no memory", voice(Engine(), mayLoad = false).languageFor("Hello"))
        val voice = voice(Engine())
        assertNull("a language it does not know", voice.languageFor("സുപ്രഭാതം"))
        assertTrue(voice.remove())
        assertFalse(voice.isReady)
        assertNull("no file", voice.languageFor("Hello"))
    }

    @Test
    fun theMemoryIsFreedAfterARest() {
        val engine = Engine()
        val voice = voice(engine, restMs = 100)
        voice.warmUp()
        until("it loads ahead") { engine.loads == 1 }
        assertTrue(engine.said.isEmpty())
        until("it is freed") { engine.frees == 1 }
        voice.say(1, "Hello.", "en", "F1", listener)
        until("and loads again") { listener.done.size == 1 && engine.loads == 2 }
    }

    @Test
    fun aSlowPhoneTakesFewerSteps() {
        val engine = Engine(secondsForASecond = 1.5)
        voice(engine).say(1, "This sentence takes far too long. So this one is made in fewer steps.", "en", "F1", listener)
        until("both are said") { listener.done.size == 1 }
        assertEquals(listOf(NaturalVoice.STEPS, NaturalVoice.FEWER_STEPS), engine.steps)
    }

    private companion object {
        const val RATE = 1000
    }
}
