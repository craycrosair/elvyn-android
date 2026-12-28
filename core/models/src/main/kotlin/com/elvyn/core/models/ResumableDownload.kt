package com.elvyn.core.models

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import kotlinx.coroutines.ensureActive
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.coroutineContext

/**
 * Downloads one file into [part] and continues there after an interruption.
 * [refuse] looks at the first megabyte and can end a download that would be useless.
 *
 * A half file may only be continued when the result can be trusted: either its digest is checked afterwards, or the
 * server confirms with the same strong ETag that the file has not changed. [marker] holds what proved it. Without
 * proof the download starts over, because two halves of different files would look like one good model (AUD-023).
 */
internal class ResumableDownload(
    private val part: File,
    private val open: (url: String, redirected: Boolean, from: Long) -> ElvynResult<HttpURLConnection>,
    private val freeBytes: () -> Long,
    private val headroomBytes: Long,
    private val maxBytes: Long,
    private val refuse: (beginning: File) -> ElvynError? = { null },
) {
    private val marker = markerOf(part)

    /** [expectedSize] is 0 when unknown. */
    suspend fun fetch(
        url: String,
        expectedSize: Long,
        digestIsChecked: Boolean,
        onProgress: (written: Long, total: Long) -> Unit,
    ): ElvynResult<Unit> {
        if (expectedSize > 0L && part.length() > expectedSize) discard()
        if (!digestIsChecked && !marker.exists()) discard()
        if (expectedSize > 0L && part.length() == expectedSize) return ElvynResult.Ok(Unit)

        var from = part.length()
        var currentUrl = url
        var redirects = 0
        var restarted = false
        while (true) {
            coroutineContext.ensureActive()
            val conn = when (val opened = open(currentUrl, redirects > 0, from)) {
                is ElvynResult.Err -> return opened
                is ElvynResult.Ok -> opened.value
            }
            try {
                val code = conn.responseCode
                if (code in REDIRECTS) {
                    val target = conn.getHeaderField("Location")
                        ?: return ElvynResult.Err(ElvynError.NetworkError("Redirect missing Location header", code))
                    if (++redirects > MAX_REDIRECTS) return ElvynResult.Err(ElvynError.NetworkError("Too many HTTP redirects."))
                    currentUrl = URL(URL(currentUrl), target).toString()
                    continue
                }
                val complete = code == 416 && digestIsChecked &&
                    ElvynStorageLayout.parseContentRangeTotal(conn.getHeaderField("Content-Range")) == from
                if (complete) return ElvynResult.Ok(Unit)
                val etag = conn.getHeaderField("ETag")?.takeUnless { it.startsWith("W/") }
                val cannotContinue = code == 416 || (code == 206 && !digestIsChecked && etag != marker.readTextOrNull())
                if (from > 0L && cannotContinue && !restarted) {
                    discard()
                    from = 0L
                    restarted = true
                    currentUrl = url
                    redirects = 0
                    continue
                }
                if (code != 200 && code != 206) {
                    return ElvynResult.Err(ElvynError.NetworkError("Server returned HTTP $code", code))
                }
                if (code == 200) from = 0L
                return receive(conn, from, expectedSize, if (digestIsChecked) "digest" else etag, onProgress)
            } finally {
                conn.disconnect()
            }
        }
    }

    private suspend fun receive(
        conn: HttpURLConnection,
        from: Long,
        expectedSize: Long,
        proof: String?,
        onProgress: (Long, Long) -> Unit,
    ): ElvynResult<Unit> {
        val announced = ElvynStorageLayout.parseContentRangeTotal(conn.getHeaderField("Content-Range"))
            ?: conn.contentLengthLong.takeIf { it > 0L }?.let { it + from }
        val total = announced ?: expectedSize
        if (total > maxBytes) return ElvynResult.Err(tooLarge())
        val needed = total - from + headroomBytes
        val free = freeBytes()
        if (total > 0L && free < needed) return ElvynResult.Err(ElvynError.StorageFull(needed, free))

        if (proof != null) marker.writeText(proof) else marker.delete()
        var written = from
        RandomAccessFile(part, "rw").use { file ->
            file.setLength(from)
            file.seek(from)
            conn.inputStream.use { source ->
                val buffer = ByteArray(BUFFER_BYTES)
                var reportedAt = 0L
                var reported = from
                var looked = false
                onProgress(written, maxOf(total, written))
                while (true) {
                    coroutineContext.ensureActive()
                    val n = source.read(buffer)
                    if (n < 0) break
                    file.write(buffer, 0, n)
                    written += n
                    if (written > maxBytes) {
                        discard()
                        return ElvynResult.Err(tooLarge())
                    }
                    if (!looked && written >= BEGINNING_BYTES) {
                        looked = true
                        refuse(part)?.let {
                            discard()
                            return ElvynResult.Err(it)
                        }
                    }
                    val now = System.currentTimeMillis()
                    if (now - reportedAt >= 120L || written - reported >= 1024L * 1024L) {
                        reportedAt = now
                        reported = written
                        onProgress(written, maxOf(total, written))
                    }
                }
            }
        }
        onProgress(written, maxOf(total, written))
        if (total > 0L && written != total) {
            return ElvynResult.Err(
                ElvynError.NetworkError("The download ended early, after ${written / MIB} of ${total / MIB} MiB. Start it again to continue.", cause = EOFException()),
            )
        }
        return ElvynResult.Ok(Unit)
    }

    fun discard() {
        part.delete()
        marker.delete()
    }

    private fun tooLarge() = ElvynError.Validation("The file is larger than the ${maxBytes / (1024 * MIB)} GiB limit for one model.")

    private fun File.readTextOrNull() = if (exists()) readText() else null

    companion object {
        private const val BUFFER_BYTES = 256 * 1024
        private const val MAX_REDIRECTS = 5
        private const val BEGINNING_BYTES = 1024 * 1024
        private const val MIB = 1024L * 1024L
        private val REDIRECTS = setOf(301, 302, 303, 307, 308)

        fun markerOf(part: File) = File(part.path + ".resume")
    }
}
