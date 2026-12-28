package com.elvyn.app

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.elvyn.core.inference.VoiceEngine
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Where sound goes. One thread plays. [play] and [finish] block, and [stop] ends them from any thread. */
interface Speaker {
    fun play(sound: FloatArray, rate: Int)

    /** Returns true when everything was heard, and false when it was not. */
    fun finish(): Boolean
    fun stop()

    /** Gives the output back until the next [play]. */
    fun close()
}

/**
 * Coco's own voice (ADR-050). It works once the user downloaded [file]. One thread makes the sound of the next sentences
 * while another plays the ones before, so a voice that is only a little faster than speech has no gaps.
 */
class NaturalVoice(
    private val engine: VoiceEngine,
    private val speaker: Speaker,
    private val file: File,
    /** False when the phone is short of memory or very hot. Then the voice of the phone reads. */
    private val mayLoad: () -> Boolean,
    private val restMs: Long = 60_000L,
) {
    /** What became of a text that was given to [say]. */
    interface Listener {
        fun onSaid(turn: Int)

        /** The voice does not work on this phone. Nothing of [texts] was heard. */
        fun onBroken(turn: Int, texts: List<String>)
    }

    private class Wanted(val turn: Int, val text: String, val language: String, val voice: String, val pieces: List<String>, val listener: Listener)
    private class Sound(val from: Wanted, val samples: FloatArray?, val rate: Int, val last: Boolean)

    private val wanted = LinkedBlockingQueue<Wanted>()
    private val sounds = ArrayBlockingQueue<Sound>(2)
    private val running = AtomicInteger() // the turn that counts. What belongs to an older one is thrown away.
    private var threads: List<Thread> = emptyList()

    @Volatile private var broken = false
    @Volatile private var closed = false

    // Changed only on the thread that makes the sound.
    @Volatile private var rate: Int? = null
    private var steps = STEPS

    val isReady: Boolean get() = file.exists()

    /** How long it took to make one second of the last sentence, in seconds. Null while nothing was said. */
    @Volatile var pace: Float? = null
        private set

    /** The language in which this voice would read [text] now, or null when another voice has to. */
    fun languageFor(text: String): String? =
        if (!isReady || broken || closed || (rate == null && !mayLoad())) null else NaturalText.language(text)

    /** Loads the model ahead of the first sentence. Returns at once. */
    fun warmUp() {
        if (isReady && !broken && !closed && rate == null && mayLoad()) put(Wanted(running.get(), "", "", "", emptyList(), NOBODY))
    }

    /** Says [text] after what was given before in the same [turn]. */
    fun say(turn: Int, text: String, language: String, voice: String, listener: Listener) {
        running.set(turn)
        put(Wanted(turn, text, language, voice, NaturalText.pieces(text, language), listener))
    }

    /** Ends what is being said. Returns at once. */
    fun stop() {
        running.incrementAndGet()
        wanted.clear()
        sounds.clear()
        engine.stop()
        speaker.stop()
    }

    /** Deletes the voice from this phone. */
    fun remove(): Boolean {
        stop()
        broken = false
        put(Wanted(FREE, "", "", "", emptyList(), NOBODY))
        return file.delete() || !file.exists()
    }

    /** A new file may work where the old one did not. */
    fun arrived() { broken = false }

    fun close() {
        closed = true
        stop()
        synchronized(this) { threads.forEach(Thread::interrupt) }
    }

    @Synchronized
    private fun put(what: Wanted) {
        if (closed) return
        if (threads.isEmpty()) threads = listOf(
            thread(name = "elvyn-voice", isDaemon = true) { untilClosed(::make) },
            thread(name = "elvyn-speaker", isDaemon = true) { untilClosed(::play) },
        )
        wanted += what
    }

    private fun untilClosed(step: () -> Unit) {
        try {
            while (!closed) step()
        } catch (_: InterruptedException) {
            // closed
        } finally {
            if (Thread.currentThread().name == "elvyn-voice") free() else speaker.close()
        }
    }

    private fun isOld(turn: Int) = turn != running.get()

    private fun make() {
        val next = wanted.poll(restMs, TimeUnit.MILLISECONDS)
        if (next == null || next.turn == FREE) return free()
        if (isOld(next.turn)) return
        val rate = rate ?: engine.load(file).also { rate = it }
        if (rate == null) {
            broken = true
            val lost = ArrayList<Wanted>().apply { add(next); wanted.drainTo(this) }.filter { it.turn == next.turn && it.text.isNotEmpty() }
            if (lost.isNotEmpty()) lost.last().listener.onBroken(next.turn, lost.map { it.text })
            return
        }
        if (next.text.isEmpty()) return // it only had to load
        next.pieces.forEachIndexed { i, piece ->
            if (isOld(next.turn)) return
            val start = System.nanoTime()
            val samples = engine.say(piece, next.language, next.voice, SPEED, steps)
            if (samples != null) keepPace((System.nanoTime() - start) / 1e9f / (samples.size.toFloat() / rate))
            sounds.put(Sound(next, samples, rate, last = i == next.pieces.lastIndex))
        }
        if (next.pieces.isEmpty()) sounds.put(Sound(next, null, rate, last = true)) // only signs that have no sound
    }

    /** Fewer steps when the voice cannot keep up with itself, for example while a reply is written. */
    private fun keepPace(timeForASecond: Float) {
        pace = timeForASecond
        if (timeForASecond > 0.85f) steps = FEWER_STEPS
        else if (timeForASecond < 0.5f) steps = STEPS
    }

    private fun free() {
        if (rate != null) engine.free()
        rate = null
    }

    private fun play() {
        val sound = sounds.poll(QUIET_MS, TimeUnit.MILLISECONDS) ?: return speaker.close()
        if (isOld(sound.from.turn)) return
        if (sound.samples != null) speaker.play(sound.samples.copyOf(sound.samples.size + (sound.rate * PAUSE_SECONDS).toInt()), sound.rate)
        if (!sound.last) return
        if (sounds.isEmpty() && !isOld(sound.from.turn)) speaker.finish()
        if (!isOld(sound.from.turn)) sound.from.listener.onSaid(sound.from.turn)
    }

    companion object {
        /** Measured with a model that rates naturalness: 6 steps sound like 8, and 4 are clearly worse (ADR-050). */
        const val STEPS = 6
        const val FEWER_STEPS = 5
        private const val SPEED = 1.05f // what its makers use
        private const val PAUSE_SECONDS = 0.2f
        private const val QUIET_MS = 2_000L
        private const val FREE = Int.MIN_VALUE
        private val NOBODY = object : Listener {
            override fun onSaid(turn: Int) = Unit
            override fun onBroken(turn: Int, texts: List<String>) = Unit
        }

        /** The ten voices of the file. */
        val VOICES = listOf("F1", "F2", "F3", "F4", "F5", "M1", "M2", "M3", "M4", "M5")
        const val DEFAULT = "F3"

        /** Stands for the voice of the phone where one of [VOICES] is chosen. */
        const val OF_THE_PHONE = "phone"
    }
}

/** The loudspeaker or headphones of the phone. All but [stop] is called by one thread. */
class PhoneSpeaker(private val attributes: AudioAttributes) : Speaker {
    @Volatile private var track: AudioTrack? = null
    @Volatile private var stops = 0
    private var openedAt = 0 // the number of stops when the track was opened
    private var written = 0L

    override fun play(sound: FloatArray, rate: Int) {
        val at = stops
        try {
            if (openedAt != at) close() // what a stop left behind
            val out = track ?: open(rate).also { track = it; openedAt = at; written = 0 }
            if (out.playState != AudioTrack.PLAYSTATE_PLAYING) out.play()
            var from = 0
            while (from < sound.size && at == stops) {
                val n = out.write(sound, from, minOf(sound.size - from, rate / 10), AudioTrack.WRITE_BLOCKING)
                if (n < 0) return close() // the output is gone. The next sentence opens a new one.
                from += n
                written += n
            }
        } catch (_: Exception) {
            close() // Android refused an output. Reading goes on without sound instead of closing the app.
        }
    }

    override fun finish(): Boolean {
        val at = stops
        val out = track ?: return false
        val end = written
        // Android starts to play only once its buffer was full, so a short "Yes." would never be heard.
        val missing = out.bufferSizeInFrames - end
        if (missing > 0) play(FloatArray(missing.toInt()), out.sampleRate)
        var heard = -1
        var still = 0
        while (at == stops && still < 20) { // a second without progress means that nothing plays any more
            val now = out.playbackHeadPosition
            if (now >= end) return true
            still = if (now == heard) still + 1 else 0
            heard = now
            Thread.sleep(50)
        }
        return false
    }

    override fun stop() {
        stops++
        try {
            track?.run { pause(); flush() } // ends a write that waits, and nothing more is heard
        } catch (_: IllegalStateException) {
            // was closed meanwhile
        }
    }

    override fun close() {
        track?.release()
        track = null
    }

    private fun open(rate: Int): AudioTrack {
        val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build()
        val least = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        return AudioTrack(attributes, format, maxOf(least, rate * Float.SIZE_BYTES / 2), AudioTrack.MODE_STREAM, AudioManager.AUDIO_SESSION_ID_GENERATE)
    }
}
