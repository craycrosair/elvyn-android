package com.elvyn.core.models

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import com.elvyn.core.common.ExtraFile
import com.elvyn.core.common.PictureParts
import kotlinx.coroutines.CancellationException
import java.io.File

/** The two files that the engine makes pictures with. They exist together or not at all. */
data class PictureFiles(val words: File, val painter: File) {
    val isReady: Boolean get() = words.exists() && painter.exists()
    val sizeBytes: Long get() = words.length() + painter.length()

    fun delete() {
        painter.delete()
        words.delete()
    }
}

/** Turns the downloaded files into [into]. Null when it worked, otherwise what went wrong. */
fun interface PicturePreparer {
    suspend fun prepare(words: File, letters: File, painter: File, checker: File, into: PictureFiles): String?
}

/**
 * Gets everything that makes pictures: downloads the parts one after the other, has the phone's own files made from them
 * and deletes them. Every part stays until all are used, so a download that is interrupted goes on where it was.
 */
internal class PictureInstaller(
    private val folder: File,
    private val into: PictureFiles,
    private val freeBytes: () -> Long,
    private val headroomBytes: Long,
    /** Fetches one file completely, continues a part of it, and checks its digest. */
    private val fetch: suspend (file: ExtraFile, part: File, onBytes: (Long) -> Unit) -> ElvynResult<Unit>,
    private val prepare: PicturePreparer,
) {
    suspend fun install(parts: PictureParts, onProgress: (TransferProgress) -> Unit): ElvynResult<Unit> {
        val missing = parts.files.sumOf { it.expectedSizeBytes - partOf(it).length() }
        val needed = missing + PREPARED_BYTES + headroomBytes
        val free = freeBytes()
        if (free < needed) return ElvynResult.Err(ElvynError.StorageFull(needed, free))

        var before = 0L
        for (file in parts.files) {
            val done = before
            val fetched = fetch(file, partOf(file)) { onProgress(TransferProgress(done + it, parts.totalBytes, "DOWNLOADING")) }
            if (fetched is ElvynResult.Err) return fetched
            before += file.expectedSizeBytes
        }

        onProgress(TransferProgress(parts.totalBytes, parts.totalBytes, "PREPARING"))
        into.delete()
        val problem = try {
            with(parts) { prepare.prepare(partOf(words), partOf(letters), partOf(painter), partOf(checker), into) }
        } catch (e: CancellationException) {
            into.delete() // the user took it back, and the engine finished all the same
            throw e
        }
        if (problem != null || !into.isReady) {
            into.delete()
            return ElvynResult.Err(ElvynError.CorruptModel("The picture maker could not be set up. ${problem.orEmpty()}".trim()))
        }
        discard(parts)
        return ElvynResult.Ok(Unit)
    }

    fun discard(parts: PictureParts) = parts.files.forEach {
        partOf(it).delete()
        ResumableDownload.markerOf(partOf(it)).delete()
    }

    private fun partOf(file: ExtraFile) = File(folder, "${file.id}.part")

    private companion object {
        /** What the phone's own two files take, measured at 376 million bytes. */
        const val PREPARED_BYTES = 380_000_000L
    }
}
