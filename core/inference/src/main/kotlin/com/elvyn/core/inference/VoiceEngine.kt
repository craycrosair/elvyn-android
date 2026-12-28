package com.elvyn.core.inference

import java.io.File

/** Turns text into sound with a model on this phone. Every call but [stop] blocks. */
interface VoiceEngine {
    /** Samples per second, or null when [file] cannot be used. */
    fun load(file: File): Int?

    /**
     * One sample for each number, from -1 to 1. Null after a [stop], or when the text cannot be said. The [text] must be
     * decomposed (NFKD). More [steps] sound better and take longer.
     */
    fun say(text: String, language: String, voice: String, speed: Float, steps: Int): FloatArray?

    /** Ends a running [say] soon. Any thread may call this. */
    fun stop()
    fun free()
}

object SupertonicEngine : VoiceEngine {
    override fun load(file: File): Int? =
        if (LlamaNativeBridge.loaded) LlamaNativeBridge.nativeVoiceLoad(file.path).takeIf { it > 0 } else null

    override fun say(text: String, language: String, voice: String, speed: Float, steps: Int): FloatArray? =
        LlamaNativeBridge.nativeVoiceSay(text, language, voice, speed, steps)

    override fun stop() { if (LlamaNativeBridge.loaded) LlamaNativeBridge.nativeVoiceStop() }
    override fun free() = LlamaNativeBridge.nativeVoiceFree()
}
