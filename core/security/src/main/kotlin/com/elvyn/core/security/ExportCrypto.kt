package com.elvyn.core.security

import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.ElvynResult
import java.nio.ByteBuffer
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated, password-derived encrypted envelope for explicit user backup exports/imports.
 * Format: [4B magic "ELVX"][1B version=1][4B iterations BE][16B salt][12B iv][ciphertext+16B tag]
 */
object ExportCrypto {
    private val MAGIC = byteArrayOf('E'.code.toByte(), 'L'.code.toByte(), 'V'.code.toByte(), 'X'.code.toByte())
    private const val VERSION: Byte = 1
    private const val SALT_LEN = 16
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val KEY_BITS = 256
    /** The OWASP recommendation for PBKDF2 with SHA-256. Older backups say 120,000 in their header and still open. */
    private const val DEFAULT_ITERATIONS = 600_000
    private const val MIN_ITERATIONS = 50_000
    private const val MAX_ITERATIONS = 1_000_000
    private const val TRANSFORMATION = "AES/GCM/NoPadding"
    private const val KDF_ALGO = "PBKDF2WithHmacSHA256"

    fun encrypt(plaintext: ByteArray, passphrase: CharArray, iterations: Int = DEFAULT_ITERATIONS): ElvynResult<ByteArray> {
        if (passphrase.size < 8) {
            return ElvynResult.Err(ElvynError.Validation("Export passphrase must be at least 8 characters.", "passphrase"))
        }
        val safeIterations = iterations.coerceIn(MIN_ITERATIONS, MAX_ITERATIONS)
        return ElvynResult.catching {
            val rng = SecureRandom()
            val salt = ByteArray(SALT_LEN).also { rng.nextBytes(it) }
            val iv = ByteArray(IV_LEN).also { rng.nextBytes(it) }
            val key = deriveKey(passphrase, salt, safeIterations)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(MAGIC + byteArrayOf(VERSION))
            val ciphertext = cipher.doFinal(plaintext)

            ByteBuffer.allocate(MAGIC.size + 1 + 4 + SALT_LEN + IV_LEN + ciphertext.size)
                .put(MAGIC)
                .put(VERSION)
                .putInt(safeIterations)
                .put(salt)
                .put(iv)
                .put(ciphertext)
                .array()
        }
    }

    fun decrypt(envelope: ByteArray, passphrase: CharArray): ElvynResult<ByteArray> {
        val headerSize = MAGIC.size + 1 + 4 + SALT_LEN + IV_LEN
        if (envelope.size <= headerSize + 16) {
            return ElvynResult.Err(ElvynError.Validation("Encrypted export file is truncated or invalid."))
        }
        return ElvynResult.catching(
            mapper = { ElvynError.Validation("Failed to decrypt export (wrong passphrase or corrupted file).", "passphrase") },
        ) {
            val buf = ByteBuffer.wrap(envelope)
            val magic = ByteArray(4).also { buf.get(it) }
            require(magic.contentEquals(MAGIC)) { "Invalid magic" }
            val version = buf.get()
            require(version == VERSION) { "Unsupported version: $version" }
            val iterations = buf.getInt()
            require(iterations in MIN_ITERATIONS..MAX_ITERATIONS) { "Invalid KDF iterations" }
            val salt = ByteArray(SALT_LEN).also { buf.get(it) }
            val iv = ByteArray(IV_LEN).also { buf.get(it) }
            val ciphertext = ByteArray(buf.remaining()).also { buf.get(it) }

            val key = deriveKey(passphrase, salt, iterations)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
            cipher.updateAAD(MAGIC + byteArrayOf(VERSION))
            cipher.doFinal(ciphertext)
        }
    }

    private fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(passphrase, salt, iterations, KEY_BITS)
        return try {
            val factory = SecretKeyFactory.getInstance(KDF_ALGO)
            val derived = factory.generateSecret(spec).encoded
            SecretKeySpec(derived, "AES")
        } finally {
            spec.clearPassword()
        }
    }
}
