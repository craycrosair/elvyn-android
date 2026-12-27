package com.elvyn.core.security

import com.elvyn.core.common.Clock
import com.elvyn.core.common.ElvynError
import com.elvyn.core.common.NetworkPurpose
import com.elvyn.core.common.OfflinePolicy
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityHardeningTest {
    @Test
    fun redirectRejectsDowngradeUnapprovedHostAndRevokedToken() {
        val policy = OfflinePolicy(initialStrictOffline = true, clock = object : Clock { override fun nowMs() = 1_000L })
        val gate = OfflineNetworkGate(policy)
        val token = policy.issueUserDownloadConsent(
            allowedHost = "huggingface.co",
            purpose = NetworkPurpose.MODEL_DOWNLOAD_USER_INITIATED,
            allowDuringStrictOffline = true,
        ).getOrNull()!!

        val httpDowngrade = gate.openRedirectHttpsGet("huggingface.co", "http://cas-bridge.xethub.hf.co/file", token)
        assertTrue(httpDowngrade.errorOrNull() is ElvynError.PermissionDenied)

        val evilHost = gate.openRedirectHttpsGet("huggingface.co", "https://attacker.example/steal", token)
        assertTrue(evilHost.errorOrNull() is ElvynError.OfflineBlocked)

        token.revoke()
        val revoked = gate.openRedirectHttpsGet("huggingface.co", "https://cas-bridge.xethub.hf.co/file", token)
        assertTrue(revoked.errorOrNull() is ElvynError.OfflineBlocked)
    }

    @Test
    fun exportCryptoDetectsSingleBitTampering() {
        val plaintext = "Private owner memory payload".toByteArray(Charsets.UTF_8)
        val pass = "StrongPassphrase123!".toCharArray()
        val env = ExportCrypto.encrypt(plaintext, pass, iterations = 50_000).getOrNull()!!

        // Flip 1 bit in ciphertext tail
        val tampered = env.copyOf()
        tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0x01).toByte()
        assertTrue(ExportCrypto.decrypt(tampered, pass).isErr)

        // Flip 1 bit in header version byte
        val badHeader = env.copyOf()
        badHeader[4] = 99
        assertTrue(ExportCrypto.decrypt(badHeader, pass).isErr)
    }
}
