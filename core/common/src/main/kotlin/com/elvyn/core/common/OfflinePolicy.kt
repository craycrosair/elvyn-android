package com.elvyn.core.common

import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicBoolean

enum class NetworkPurpose {
    MODEL_DOWNLOAD_USER_INITIATED,
    MODEL_CATALOG_REFRESH_USER_INITIATED,
}

/**
 * Single-purpose, expiring consent token issued only from an explicit user action.
 * Inference, memory, documents, and agent paths never obtain one.
 */
data class DownloadConsentToken(
    val id: String,
    val purpose: NetworkPurpose,
    val allowedHost: String,
    val expiresAtMs: Long,
    val revoked: AtomicBoolean = AtomicBoolean(false),
) {
    fun isValidFor(host: String, nowMs: Long): Boolean {
        if (revoked.get()) return false
        if (nowMs > expiresAtMs) return false
        return allowedHost.equals(host, ignoreCase = true)
    }

    fun revoke() {
        revoked.set(true)
    }
}

@Serializable
data class NetworkAuditEntry(
    val timestampMs: Long,
    val host: String,
    val purpose: String,
    val allowed: Boolean,
    val reason: String,
)

/**
 * Centralized offline policy. Defaults to Strict Offline Mode = true.
 * Persisted state is loaded from encrypted app_settings on startup.
 */
class OfflinePolicy(
    initialStrictOffline: Boolean = true,
    private val clock: Clock = SystemClock,
    private val idGenerator: IdGenerator = UuidIdGenerator,
) {
    @Volatile
    var strictOfflineMode: Boolean = initialStrictOffline
        private set

    private val auditLock = Any()
    private val _recentEvents = ArrayDeque<NetworkAuditEntry>(128)

    fun setStrictOfflineMode(enabled: Boolean) {
        strictOfflineMode = enabled
    }

    /**
     * Explicit user consent for one host (e.g., huggingface.co) for a bounded window.
     * Even in Strict Offline Mode, consent is only granted via direct user action in Model Library.
     */
    fun issueUserDownloadConsent(
        allowedHost: String,
        purpose: NetworkPurpose,
        ttlMs: Long = 30 * 60 * 1000L,
        allowDuringStrictOffline: Boolean = false,
    ): ElvynResult<DownloadConsentToken> {
        val cleanHost = allowedHost.trim().lowercase()
        if (cleanHost.isEmpty() || cleanHost.contains('/') || cleanHost.contains(' ')) {
            return ElvynResult.Err(ElvynError.Validation("Invalid host for download consent", "host"))
        }
        if (strictOfflineMode && !allowDuringStrictOffline) {
            record(cleanHost, purpose.name, false, "STRICT_OFFLINE_ACTIVE")
            return ElvynResult.Err(ElvynError.OfflineBlocked())
        }
        return ElvynResult.Ok(
            DownloadConsentToken(
                id = idGenerator.newId("consent"),
                purpose = purpose,
                allowedHost = cleanHost,
                expiresAtMs = clock.nowMs() + ttlMs.coerceIn(60_000L, 4 * 60 * 60 * 1000L),
            ),
        )
    }

    fun checkOutboundAllowed(host: String, token: DownloadConsentToken?): ElvynResult<Unit> {
        val now = clock.nowMs()
        val cleanHost = host.trim().lowercase()
        if (token == null) {
            record(cleanHost, "NONE", false, "NO_CONSENT_TOKEN")
            return ElvynResult.Err(ElvynError.OfflineBlocked("Outbound network blocked: no explicit user download consent."))
        }
        if (!token.isValidFor(cleanHost, now)) {
            record(cleanHost, token.purpose.name, false, "INVALID_OR_EXPIRED_TOKEN")
            return ElvynResult.Err(ElvynError.OfflineBlocked("Outbound network blocked: download consent token invalid, revoked, or expired."))
        }
        record(cleanHost, token.purpose.name, true, "USER_CONSENT_VERIFIED")
        return ElvynResult.Ok(Unit)
    }

    fun recentAuditEvents(): List<NetworkAuditEntry> = synchronized(auditLock) {
        _recentEvents.toList()
    }

    private fun record(host: String, purpose: String, allowed: Boolean, reason: String) {
        synchronized(auditLock) {
            if (_recentEvents.size >= 128) _recentEvents.removeFirst()
            _recentEvents.addLast(NetworkAuditEntry(clock.nowMs(), host, purpose, allowed, reason))
        }
    }
}
