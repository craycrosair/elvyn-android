package com.elvyn.core.security

import com.elvyn.core.common.Clock
import com.elvyn.core.common.DownloadConsentToken
import com.elvyn.core.common.NetworkPurpose
import com.elvyn.core.common.OfflinePolicy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityCoreTest {
    @Test
    fun exportCryptoRoundTripAndRejectsWrongPassphrase() {
        val payload = "{\"memories\":[{\"id\":\"m1\",\"content\":\"Prefers Kotlin\"}]}".toByteArray(Charsets.UTF_8)
        val pass = "CorrectHorseBattery1!".toCharArray()
        val encrypted = ExportCrypto.encrypt(payload, pass, iterations = 50_000)
        assertTrue(encrypted.isOk)
        val bytes = encrypted.getOrNull()!!

        val decrypted = ExportCrypto.decrypt(bytes, pass)
        assertTrue(decrypted.isOk)
        assertArrayEquals(payload, decrypted.getOrNull()!!)

        val wrong = ExportCrypto.decrypt(bytes, "WrongPassphrase99!".toCharArray())
        assertTrue(wrong.isErr)
    }

    @Test
    fun networkGateRejectsPlainHttpAndMissingConsent() {
        val policy = OfflinePolicy(initialStrictOffline = true, clock = object : Clock { override fun nowMs() = 1000L })
        val gate = OfflineNetworkGate(policy)

        val token: DownloadConsentToken = policy.issueUserDownloadConsent(
            allowedHost = "huggingface.co",
            purpose = NetworkPurpose.MODEL_DOWNLOAD_USER_INITIATED,
            allowDuringStrictOffline = true,
        ).getOrNull()!!

        assertTrue(gate.openHttpsGet("http://huggingface.co/model.gguf", token).isErr)
        assertTrue(gate.openHttpsGet("https://huggingface.co/model.gguf", null).isErr)
        assertTrue(gate.openHttpsGet("https://tracker.example.com/ping", token).isErr)
        assertTrue(gate.isAllowedRedirectHost("huggingface.co", "cas-bridge.xethub.hf.co"))
        assertTrue(!gate.isAllowedRedirectHost("huggingface.co", "evil.example.org"))
        assertTrue(!gate.isAllowedRedirectHost("huggingface.co", "d1234.cloudfront.net"))
    }

    /** AUD-026: new backups cost an attacker five times more, and backups made before still open. */
    @Test
    fun newBackupsUseMoreIterationsAndOldOnesStillOpen() {
        val pass = "CorrectHorseBattery".toCharArray()
        val new = ExportCrypto.encrypt("data".toByteArray(), pass).getOrNull()!!
        assertEquals(600_000, java.nio.ByteBuffer.wrap(new, 5, 4).getInt())
        val old = ExportCrypto.encrypt("data".toByteArray(), pass, iterations = 120_000).getOrNull()!!
        for (backup in listOf(new, old)) assertArrayEquals("data".toByteArray(), ExportCrypto.decrypt(backup, pass).getOrNull()!!)
    }
}
