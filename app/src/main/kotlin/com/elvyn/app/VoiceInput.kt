package com.elvyn.app

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What was heard so far. */
data class Hearing(val text: String = "")

/**
 * Speech to text with the recogniser that Android runs on the phone itself. The ordinary recogniser may send the voice
 * to a server, so it is never used, and phones without the other one get no microphone button. Main thread only.
 */
class VoiceInput(context: Context, private val onText: (String) -> Unit, private val onProblem: (String) -> Unit) {
    private val app = context.applicationContext
    private var recognizer: SpeechRecognizer? = null
    private val mutableHearing = MutableStateFlow<Hearing?>(null)

    /** Null while the microphone is off. */
    val hearing: StateFlow<Hearing?> = mutableHearing

    fun start() {
        if (Build.VERSION.SDK_INT < 31 || mutableHearing.value != null) return
        cancel()
        mutableHearing.value = Hearing()
        recognizer = try {
            listen()
        } catch (_: Exception) { // the service can disappear between the check and the call
            mutableHearing.value = null
            onProblem(say(R.string.voice_input_does_not_work_on_this))
            null
        }
    }

    /** Ends listening and keeps what was said. */
    fun finish() {
        recognizer?.stopListening()
    }

    /** Ends listening and drops what was said. */
    fun cancel() {
        recognizer?.destroy()
        recognizer = null
        mutableHearing.value = null
    }

    @RequiresApi(31)
    private fun listen(): SpeechRecognizer {
        val speech = SpeechRecognizer.createOnDeviceSpeechRecognizer(app)
        speech.setRecognitionListener(object : RecognitionListener {
            override fun onPartialResults(partial: Bundle) {
                val text = best(partial)
                if (text.isNotEmpty() && mutableHearing.value != null) mutableHearing.value = Hearing(text)
            }

            override fun onResults(results: Bundle) = end(best(results).ifEmpty { mutableHearing.value?.text.orEmpty() }, null)

            override fun onError(error: Int) {
                val heard = mutableHearing.value?.text.orEmpty()
                end(heard, if (heard.isEmpty()) problem(error) else null)
            }

            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        speech.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
                .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true),
        )
        return speech
    }

    private fun end(text: String, problem: String?) {
        if (mutableHearing.value == null) return
        cancel()
        if (text.isNotEmpty()) onText(text)
        problem?.let(onProblem)
    }

    private fun best(results: Bundle) = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim().orEmpty()

    companion object {
        fun isAvailable(context: Context): Boolean = Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)

        /** Null when nothing went wrong, only nothing was said. */
        internal fun problem(error: Int): String? = when (error) {
            SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT, SpeechRecognizer.ERROR_CLIENT -> null
            SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> say(R.string.coco_pocket_ai_needs_the_microphone_permission)
            ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE ->
                say(R.string.android_has_no_offline_speech_recognition_for)
            SpeechRecognizer.ERROR_AUDIO, SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> say(R.string.the_microphone_is_in_use_try_again)
            else -> say(R.string.androids_speech_recognition_stopped_error, error)
        }

        // Added in Android 12, so the names are not there on older phones.
        private const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
        private const val ERROR_LANGUAGE_UNAVAILABLE = 13
    }
}
