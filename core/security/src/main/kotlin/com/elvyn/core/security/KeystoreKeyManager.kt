package com.elvyn.core.security

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android Keystore-backed key wrapping (AES-256-GCM) for the SQLCipher database key.
 * Does NOT use deprecated androidx.security:security-crypto / EncryptedSharedPreferences.
 *
 * The wrapped random 256-bit DB key is stored as base64 ciphertext + IV inside app-private
 * SharedPreferences excluded from backup by the manifest rules; the master KEK never leaves Android Keystore hardware/TEE.
 */
class KeystoreKeyManager(private val context: Context) {
    private val gcmTagBits = 128

    private fun getOrCreateMasterKey(): SecretKey {
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = ks.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    /**
     * Returns the raw 32-byte SQLCipher passphrase bytes. Caller should zero the returned array
     * after opening the database.
     *
     * Fails closed: a half-present envelope is never overwritten, and a key that could not be
     * persisted is never returned, because either would leave the database permanently unreadable.
     */
    fun getOrCreateDatabaseKey(): ByteArray {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val wrappedB64 = prefs.getString(ENTRY_WRAPPED_KEY, null)
        val ivB64 = prefs.getString(ENTRY_IV, null)
        val kek = getOrCreateMasterKey()

        if (wrappedB64 != null && ivB64 != null) {
            val iv = Base64.decode(ivB64, Base64.NO_WRAP)
            val wrapped = Base64.decode(wrappedB64, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, kek, GCMParameterSpec(gcmTagBits, iv))
            return cipher.doFinal(wrapped)
        }

        check(wrappedB64 == null && ivB64 == null) {
            "Database key envelope is incomplete; refusing to replace it with a new key."
        }

        val rawKey = ByteArray(32)
        SecureRandom().nextBytes(rawKey)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, kek)
        val wrapped = cipher.doFinal(rawKey)
        val iv = cipher.iv

        val persisted = prefs.edit()
            .putString(ENTRY_WRAPPED_KEY, Base64.encodeToString(wrapped, Base64.NO_WRAP))
            .putString(ENTRY_IV, Base64.encodeToString(iv, Base64.NO_WRAP))
            .commit()
        if (!persisted) {
            rawKey.fill(0)
            error("Could not persist the wrapped database key.")
        }
        return rawKey
    }

    /**
     * Destroys the wrapped DB key envelope and Keystore master key synchronously (best-effort crypto-shredding).
     * Note: Does not promise forensic NAND flash erasure of prior ciphertext blocks.
     * Returns true when both the preference envelope and Keystore alias are confirmed absent.
     */
    fun destroyDatabaseKey(): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val cleared = prefs.edit().clear().commit()
        val deletedPrefs = try {
            context.deleteSharedPreferences(PREFS_NAME)
        } catch (_: Exception) {
            cleared
        }
        val ks = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        if (ks.containsAlias(KEY_ALIAS)) {
            ks.deleteEntry(KEY_ALIAS)
        }
        val aliasGone = !ks.containsAlias(KEY_ALIAS)
        return (cleared || deletedPrefs) && aliasGone
    }

    companion object {
        // The app was called ELVYN first. Another name here would lock everyone out of their chats.
        internal const val KEY_ALIAS = "elvyn_db_master_kek_v1"
        internal const val PREFS_NAME = "elvyn_keystore_envelope"
        internal const val ENTRY_WRAPPED_KEY = "db_key_wrapped_v1"
        internal const val ENTRY_IV = "db_key_iv_v1"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
