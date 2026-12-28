package com.elvyn.core.security

import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One large block of bytes in an encrypted file. Read and written in pieces, so that it is never in memory twice.
 *
 * Every file has a key of its own, made from the caller's key, a random salt and a label. A file therefore opens only
 * under the label it was written for, and pieces cannot be moved, dropped or taken from another file: each is numbered,
 * and the total size is part of what is checked.
 */
object SealedFile {
    private const val MAGIC = 0x454C5653 // "ELVS"
    private const val SALT_BYTES = 32
    private const val PIECE = 1 shl 20
    private const val TAG_BYTES = 16
    private const val HEAD_BYTES = 4 + SALT_BYTES + 8L

    /** Writes beside [file] first, so an interrupted write leaves the old file or none, never half of one. */
    @Throws(IOException::class)
    fun write(file: File, key: ByteArray, label: String, data: ByteBuffer) {
        val part = File(file.path + ".part")
        try {
            val salt = ByteArray(SALT_BYTES).also { SecureRandom().nextBytes(it) }
            val size = data.remaining().toLong()
            val fileKey = keyOf(key, salt, label, size)
            DataOutputStream(part.outputStream()).use { out ->
                out.writeInt(MAGIC)
                out.write(salt)
                out.writeLong(size)
                val sealed = ByteBuffer.allocate(PIECE + TAG_BYTES)
                var number = 0
                while (data.hasRemaining()) {
                    val piece = data.slice().apply { limit(minOf(PIECE, remaining())) }
                    data.position(data.position() + piece.remaining())
                    sealed.clear()
                    cipher(Cipher.ENCRYPT_MODE, fileKey, number++).doFinal(piece, sealed)
                    out.write(sealed.array(), 0, sealed.position())
                }
            }
            if (!part.renameTo(file)) throw IOException("The file could not be put in its place.")
        } catch (e: GeneralSecurityException) {
            throw IOException("The file could not be encrypted.", e)
        } finally {
            part.delete()
        }
    }

    /**
     * Fills the buffer that [allocate] returns for the size, or returns null when it returns none. Throws when the file
     * was changed, belongs to another label or key, or is not complete. What was written to the buffer until then is void.
     */
    @Throws(IOException::class)
    fun read(file: File, key: ByteArray, label: String, allocate: (Long) -> ByteBuffer?): ByteBuffer? =
        DataInputStream(file.inputStream()).use { input ->
            if (input.readInt() != MAGIC) throw IOException("Not a file of this app.")
            val salt = ByteArray(SALT_BYTES).also(input::readFully)
            val size = input.readLong()
            val pieces = (size + PIECE - 1) / PIECE
            // Checked before anything is allocated, because the size is only proven by the pieces.
            if (size <= 0 || file.length() != HEAD_BYTES + size + pieces * TAG_BYTES) throw IOException("The file is not complete.")
            val fileKey = keyOf(key, salt, label, size)
            val out = allocate(size) ?: return null
            val sealed = ByteArray(PIECE + TAG_BYTES)
            try {
                var left = size
                var number = 0
                while (left > 0) {
                    val length = minOf(PIECE.toLong(), left).toInt() + TAG_BYTES
                    input.readFully(sealed, 0, length)
                    cipher(Cipher.DECRYPT_MODE, fileKey, number++).doFinal(ByteBuffer.wrap(sealed, 0, length), out)
                    left -= length - TAG_BYTES
                }
            } catch (e: GeneralSecurityException) {
                throw IOException("The file was changed.", e)
            }
            out.apply { flip() }
        }

    private fun keyOf(key: ByteArray, salt: ByteArray, label: String, size: Long): SecretKeySpec {
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }
        mac.update(salt)
        mac.update(ByteBuffer.allocate(8).putLong(size).array())
        return SecretKeySpec(mac.doFinal(label.toByteArray()), "AES")
    }

    /** The key is new for every file, so counting the pieces never repeats a number under one key. */
    private fun cipher(mode: Int, key: SecretKeySpec, number: Int): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply { init(mode, key, GCMParameterSpec(TAG_BYTES * 8, ByteBuffer.allocate(12).putInt(8, number).array())) }
}
