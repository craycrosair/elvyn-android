package com.elvyn.app

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Reads and writes files the user picked. The other side is any app, so nothing about size or success is assumed. */
internal object SafeFiles {
    const val MAX_BACKUP_BYTES = 64 * 1024 * 1024

    /** Null when the stream holds more than [maxBytes]. Never keeps more than that in memory (AUD-012). */
    fun readAtMost(input: InputStream, maxBytes: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) return out.toByteArray()
            if (out.size() + n > maxBytes) return null
            out.write(buffer, 0, n)
        }
    }

    /**
     * Writes [bytes] and reads them back. A backup that is only believed to exist is worse than an error, so everything
     * but an exact copy throws (AUD-017).
     */
    fun writeAndCheck(bytes: ByteArray, openOutput: () -> OutputStream?, openInput: () -> InputStream?) {
        val output = openOutput() ?: throw IOException(say(R.string.the_chosen_place_could_not_be_opened))
        output.use { it.write(bytes) }
        val written = openInput()?.use { readAtMost(it, bytes.size) }
        if (written == null || !written.contentEquals(bytes)) {
            throw IOException(say(R.string.the_file_could_not_be_read_back))
        }
    }
}
