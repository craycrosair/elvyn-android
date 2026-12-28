package com.elvyn.app

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Reads text with a voice of this phone. Only voices that work without a network are used, because others send the text
 * to a server. Use it from one thread.
 */
class ReadAloud(context: Context, private val onProblem: (String) -> Unit) {
    private val app = context.applicationContext
    private val audio = app.getSystemService(AudioManager::class.java)
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change -> if (change < 0 && change != AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK) stop() }
        .build()

    private val main = Handler(Looper.getMainLooper())
    private var engine: TextToSpeech? = null
    private var ready = false
    private val waiting = ArrayDeque<String>()
    private var queued = 0
    private var number = 0

    /** False while more text may come, so that a pause between two sentences does not look like the end. */
    private var complete = true

    private val mutableSpeaking = MutableStateFlow<String?>(null)

    /** The id of the message that is being read, or null. */
    val speaking: StateFlow<String?> = mutableSpeaking

    /** Starts with [text] and stops what was read before. With [more], further text follows through [add]. */
    @Synchronized
    fun start(messageId: String, text: String, more: Boolean = false) {
        stop()
        mutableSpeaking.value = messageId
        complete = !more
        audio.requestAudioFocus(focus)
        if (text.isNotBlank()) add(messageId, text) else endIfDone()
    }

    @Synchronized
    fun add(messageId: String, text: String) {
        if (mutableSpeaking.value != messageId || text.isBlank()) return
        if (ready) say(text) else {
            waiting += text
            open()
        }
    }

    /** Nothing more comes for [messageId]. */
    @Synchronized
    fun finish(messageId: String) {
        if (mutableSpeaking.value != messageId) return
        complete = true
        endIfDone()
    }

    @Synchronized
    fun stop() {
        waiting.clear()
        queued = 0
        number++
        complete = true
        engine?.stop()
        if (mutableSpeaking.value != null) audio.abandonAudioFocusRequest(focus)
        mutableSpeaking.value = null
    }

    @Synchronized
    fun close() {
        stop()
        engine?.shutdown()
        engine = null
        ready = false
    }

    private fun open() {
        if (engine != null) return
        // On a phone without any voice Android answers before the constructor returns, so the answer waits its turn (BUG-059).
        lateinit var made: TextToSpeech
        made = TextToSpeech(app) { status -> main.post { opened(made, status == TextToSpeech.SUCCESS) } }
        engine = made
    }

    @Synchronized
    private fun opened(tts: TextToSpeech, works: Boolean) {
        if (tts !== engine) return // closed meanwhile
        if (!works) {
            engine = null
            tts.shutdown()
            return fail("This phone has no voice to read with. Android's settings have one under Text-to-speech.")
        }
        ready = true
        tts.setAudioAttributes(attributes)
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String) = Unit
            override fun onDone(id: String) = ended(id)
            override fun onStop(id: String, interrupted: Boolean) = Unit

            @Deprecated("Android still asks for it")
            override fun onError(id: String) = ended(id)
        })
        while (waiting.isNotEmpty() && ready) say(waiting.removeFirst())
    }

    private fun say(text: String) {
        val tts = engine ?: return
        val language = SpokenText.language(text)
        val voice = pickVoice(tts, language)
        if (voice == null) {
            val name = Locale.forLanguageTag(language ?: Locale.getDefault().language).getDisplayLanguage(Locale.ENGLISH)
            return fail("This phone has no offline voice for $name. Android's settings can add one under Text-to-speech.")
        }
        tts.voice = voice
        for (piece in SpokenText.pieces(text, TextToSpeech.getMaxSpeechInputLength() - 1)) {
            if (tts.speak(piece, TextToSpeech.QUEUE_ADD, null, "$number") != TextToSpeech.SUCCESS) return fail("The voice of this phone does not answer.")
            queued++
        }
    }

    private fun pickVoice(tts: TextToSpeech, language: String?): Voice? {
        val voices = try { tts.voices } catch (_: Exception) { null } ?: return null // some engines fail here
        val offline = voices.filter { !it.isNetworkConnectionRequired && TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
        val phone = Locale.getDefault()
        fun best(wanted: String) = offline.filter { it.locale.language == Locale.forLanguageTag(wanted).language }
            .maxWithOrNull(compareBy({ it.locale.country == phone.country }, { it.quality }, { it.name }))
        // For Latin letters the phone's own language, unless that is written with other letters.
        return if (language != null) best(language)
        else phone.language.takeIf { SpokenText.language(phone.getDisplayLanguage(phone)) == null }?.let(::best) ?: best("en")
    }

    @Synchronized
    private fun ended(id: String) {
        if (id != "$number") return // of a text that was stopped
        queued--
        endIfDone()
    }

    private fun endIfDone() {
        if (complete && queued <= 0 && waiting.isEmpty()) {
            if (mutableSpeaking.value != null) audio.abandonAudioFocusRequest(focus)
            mutableSpeaking.value = null
        }
    }

    private fun fail(why: String) {
        stop()
        onProblem(why)
    }
}
