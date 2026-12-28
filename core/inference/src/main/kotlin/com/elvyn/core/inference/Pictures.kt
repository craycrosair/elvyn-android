package com.elvyn.core.inference

import java.io.File

/** What came of one picture. */
sealed interface PictureResult {
    class Done(val picture: PhotoPixels) : PictureResult
    data object Stopped : PictureResult
    data object TooHot : PictureResult

    /** The model that looks at every finished picture says that this one should not be shown. */
    data object NotFitting : PictureResult

    /** There was not enough free memory, so nothing was started. */
    data object NoMemory : PictureResult
    data class Failed(val why: String) : PictureResult
}

/** Makes pictures from words, on this phone (docs/PICTURES.md). Every call blocks and belongs on the native thread. */
interface PictureEngine {
    /** Turns the four downloaded files into the two that [makePicture] reads. Null when it worked, otherwise what went wrong. */
    fun preparePictures(words: File, letters: File, painter: File, checker: File, toWords: File, toPainter: File): String?

    /** [onProgress] is asked about eighty times. When it says false, the picture is given up. */
    fun makePicture(words: File, painter: File, text: String, seed: Long, onProgress: (done: Int, all: Int) -> Boolean): PictureResult

    companion object {
        /** Points on each side of a picture. The model knows no other size. */
        const val SIDE = 512

        /** What has to be free for either call: 550 million bytes were measured on an ARM server, and Android needs some too. */
        const val MEMORY_BYTES = 700L * 1024 * 1024
    }
}

internal interface NativePictureListener {
    fun onProgress(done: Int, all: Int): Boolean
}

/** elvyn::PictureEnd of elvyn_pictures.h. */
internal fun pictureResult(end: Int, rgb: ByteArray, lastError: () -> String): PictureResult = when (end) {
    0 -> PictureResult.Done(PhotoPixels(rgb, PictureEngine.SIDE, PictureEngine.SIDE))
    1 -> PictureResult.Stopped
    3 -> PictureResult.TooHot
    4 -> PictureResult.NotFitting
    else -> PictureResult.Failed(lastError())
}
