package com.elvyn.core.inference

import java.io.File
import kotlin.math.sqrt

/** Turns texts into directions that can be compared. Every call blocks. */
interface MeaningEngine {
    fun load(file: File): Boolean

    /** Null when the text cannot be read or nothing is loaded. */
    fun of(text: String): ByteArray?
    fun free()

    companion object {
        /** 1 for the same direction, 0 for texts that have nothing to do with each other. */
        fun likeness(a: ByteArray, b: ByteArray): Float {
            if (a.size != b.size) return 0f
            var dot = 0
            var aa = 0
            var bb = 0
            for (i in a.indices) {
                val x = a[i].toInt()
                val y = b[i].toInt()
                dot += x * y
                aa += x * x
                bb += y * y
            }
            return if (aa == 0 || bb == 0) 0f else dot / sqrt(aa.toFloat() * bb.toFloat())
        }
    }
}

object LlamaMeaningEngine : MeaningEngine {
    private const val THREADS = 4

    override fun load(file: File): Boolean = LlamaNativeBridge.loaded && LlamaNativeBridge.nativeMeaningLoad(file.path, THREADS)
    override fun of(text: String): ByteArray? = LlamaNativeBridge.nativeMeaningOf(text)
    override fun free() = LlamaNativeBridge.nativeMeaningFree()
}
