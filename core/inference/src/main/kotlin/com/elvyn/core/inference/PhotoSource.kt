package com.elvyn.core.inference

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import java.io.File

/** A picture as three bytes for each point: red, green and blue. */
class PhotoPixels(val rgb: ByteArray, val width: Int, val height: Int)

/** Where the engine gets the photos of a chat, and the file with which a model reads them. */
interface PhotoSource {
    fun pixels(photoId: String): PhotoPixels?

    /** The photo reader of a model, or why it cannot be used now. */
    fun readerFor(modelId: String): ElvynResult<File>
}

/** The native side of reading photos. */
internal interface NativePhotos {
    fun knows(photoId: String): Boolean
    fun read(photoId: String, reader: File, pixels: PhotoPixels): Int
    fun lastError(): String
}

/**
 * Makes sure that the engine has read every photo of a prompt. Reading one takes seconds, and the result is kept while
 * the model stays loaded. Returns null when all are there, else what went wrong.
 */
internal fun readPhotos(
    ids: List<String>,
    modelId: String,
    source: PhotoSource?,
    native: NativePhotos,
    isStopped: () -> Boolean,
): ElvynError? {
    val missing = ids.distinct().filterNot(native::knows)
    if (missing.isEmpty()) return null
    val reader = when (val found = source?.readerFor(modelId)) {
        null -> return ElvynError.Validation("This model cannot see photos.")
        is ElvynResult.Err -> return found.error
        is ElvynResult.Ok -> found.value
    }
    for (id in missing) {
        if (isStopped()) return ElvynError.Cancelled()
        val pixels = source.pixels(id) ?: return ElvynError.NotFound("Photo", id)
        val status = native.read(id, reader, pixels)
        if (status != NativeStatus.OK) return ElvynError.NativeError(status, native.lastError().ifBlank { "The photo could not be read." })
    }
    return if (isStopped()) ElvynError.Cancelled() else null
}
